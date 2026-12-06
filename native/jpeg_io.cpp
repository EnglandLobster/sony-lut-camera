#include "core.hpp"
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cerrno>
#include <fcntl.h>
#include <setjmp.h>
#include <stdexcept>
#include <unistd.h>
#include <jpeglib.h>
#include <memory>
#include <time.h>

namespace sl {
namespace {
struct Error { jpeg_error_mgr base; jmp_buf jump; char message[JMSG_LENGTH_MAX]; };
void fail(j_common_ptr p) {
    Error* e=reinterpret_cast<Error*>(p->err);
    (*p->err->format_message)(p,e->message);longjmp(e->jump,1);
}
void warning(j_common_ptr p,int level) { if(level<0) fail(p); }
struct State {
    jpeg_decompress_struct d; jpeg_compress_struct c; Error de,ce;
    FILE *in=nullptr,*out=nullptr;
    bool dr=false,cr=false,owned=false,success=false;
    char inputBuffer[256*1024],outputBuffer[256*1024];
    double readBuffer=0,writeBuffer=0;
    boolean (*fill)(j_decompress_ptr)=nullptr;
    boolean (*empty)(j_compress_ptr)=nullptr;
    void (*finishDestination)(j_compress_ptr)=nullptr;
    uint8_t* rows=nullptr;
    std::string output;
    std::vector<uint8_t> markerBuffer;
    unsigned char* memoryJpeg=nullptr;
    unsigned long memoryJpegSize=0;
    State() {
        std::memset(&d,0,sizeof(d));std::memset(&c,0,sizeof(c));
        d.err=jpeg_std_error(&de.base);de.base.error_exit=fail;de.base.emit_message=warning;
        c.err=jpeg_std_error(&ce.base);ce.base.error_exit=fail;ce.base.emit_message=warning;
    }
    ~State() {
        if(d.mem) jpeg_destroy_decompress(&d);
        if(c.mem) jpeg_destroy_compress(&c);
        if(in) fclose(in);if(out) fclose(out);free(rows);free(memoryJpeg);
        if(owned && !success) unlink(output.c_str());
    }
};
boolean timed_read(j_decompress_ptr d) {
    State* s=static_cast<State*>(d->client_data);double t=milliseconds();
    boolean ok=s->fill(d);s->readBuffer+=milliseconds()-t;return ok;
}
boolean timed_write(j_compress_ptr c) {
    State* s=static_cast<State*>(c->client_data);double t=milliseconds();
    boolean ok=s->empty(c);s->writeBuffer+=milliseconds()-t;return ok;
}
void timed_finish_destination(j_compress_ptr c) {
    State* s=static_cast<State*>(c->client_data);double t=milliseconds();
    s->finishDestination(c);s->writeBuffer+=milliseconds()-t;
}
unsigned u16(const uint8_t* p,bool le) { return le?p[0]|unsigned(p[1])<<8:unsigned(p[0])<<8|p[1]; }
unsigned u32(const uint8_t* p,bool le) {
    return le?p[0]|unsigned(p[1])<<8|unsigned(p[2])<<16|unsigned(p[3])<<24:
        unsigned(p[0])<<24|unsigned(p[1])<<16|unsigned(p[2])<<8|p[3];
}
void put32(uint8_t* p,unsigned v,bool le) { for(int i=0;i<4;++i) p[le?i:3-i]=uint8_t(v>>(i*8)); }
void dimensions(uint8_t* t,size_t length,unsigned offset,bool le,int w,int h,bool exif,bool detach=true) {
    if(offset>length || length-offset<2) return;
    unsigned n=u16(t+offset,le);
    if(size_t(n)*12+6>length-offset) return;
    for(unsigned i=0;i<n;++i) {
        uint8_t* e=t+offset+2+i*12;unsigned tag=u16(e,le),type=u16(e+2,le),count=u32(e+4,le);
        if(!exif && tag==0x8769 && type==4 && count==1) dimensions(t,length,u32(e+8,le),le,w,h,true);
        int value=(tag==(exif?0xa002:0x100))?w:(tag==(exif?0xa003:0x101))?h:0;
        if(value && count==1 && (type==3 || type==4)) {
            if(type==4) put32(e+8,value,le);
            else { e[le?8:9]=uint8_t(value);e[le?9:8]=uint8_t(value>>8); }
        }
    }
    // A thumbnail copied from the original would have the old colour. Detach IFD1.
    if(!exif&&detach) put32(t+offset+2+n*12,0,le);
}
bool marker_is(jpeg_saved_marker_ptr m,int app,const char* id,size_t bytes) {
    return m->marker==JPEG_APP0+app && m->data_length>=bytes && !memcmp(m->data,id,bytes);
}
bool exif_marker(jpeg_saved_marker_ptr m) {
    return m->data_length>=14 && marker_is(m,1,"Exif\0\0",6);
}
bool ifd_fits(unsigned at,size_t length,const uint8_t* t,bool le) {
    return at>=8 && at<=length && length-at>=6 && size_t(u16(t+at,le))*12+6<=length-at;
}
// Decode and grade only a bounded embedded thumbnail. This state owns its
// libjpeg memory destination even when a codec longjmps on malformed EXIF.
bool grade_thumbnail(State* s,const uint8_t* input,unsigned bytes,const Lut* lut,int strength,int quality) {
    if(setjmp(s->de.jump)||setjmp(s->ce.jump))return false;
    jpeg_create_decompress(&s->d);
    jpeg_mem_src(&s->d,input,bytes);
    jpeg_read_header(&s->d,TRUE);
    if(s->d.num_components!=3||s->d.image_width>512||s->d.image_height>512||s->d.progressive_mode)return false;
    s->d.out_color_space=JCS_RGB;
    jpeg_start_decompress(&s->d);
    s->rows=static_cast<uint8_t*>(malloc(size_t(s->d.output_width)*3));
    if(!s->rows)throw std::bad_alloc();
    jpeg_create_compress(&s->c);
    // Supply an owned buffer up front. If the fixed capacity would be
    // exceeded, discard this thumbnail instead of expanding the APP1 marker.
    constexpr size_t capacity=65536;
    s->memoryJpeg=static_cast<unsigned char*>(malloc(capacity));
    if(!s->memoryJpeg)throw std::bad_alloc();
    s->memoryJpegSize=capacity;
    jpeg_mem_dest(&s->c,&s->memoryJpeg,&s->memoryJpegSize);
    s->c.dest->empty_output_buffer=[](j_compress_ptr c)->boolean {fail(reinterpret_cast<j_common_ptr>(c));return FALSE;};
    s->c.image_width=s->d.output_width;s->c.image_height=s->d.output_height;
    s->c.input_components=3;s->c.in_color_space=JCS_RGB;
    jpeg_set_defaults(&s->c);jpeg_set_quality(&s->c,quality,TRUE);
    jpeg_start_compress(&s->c,TRUE);
    while(s->d.output_scanline<s->d.output_height) {
        JSAMPROW row=s->rows;
        if(jpeg_read_scanlines(&s->d,&row,1)!=1)return false;
        if(lut)lut->apply(row,s->d.output_width,strength);
        if(jpeg_write_scanlines(&s->c,&row,1)!=1)return false;
    }
    jpeg_finish_decompress(&s->d);jpeg_finish_compress(&s->c);
    return true;
}

void prepare_exif_thumbnail(State* s,const Lut* lut,const FileOptions& options,jpeg_saved_marker_ptr m) {
    // TIFF and MakerNote offsets remain byte-for-byte stable. Replace the
    // payload only if it ends the APP1 segment, so nothing else can move.
    uint8_t* t=m->data+6;size_t length=m->data_length-6;
    bool le=t[0]=='I'&&t[1]=='I';
    if(!(le||(t[0]=='M'&&t[1]=='M'))||u16(t+2,le)!=42)return;
    unsigned ifd0=u32(t+4,le);
    if(!ifd_fits(ifd0,length,t,le))return;
    uint8_t* next=t+ifd0+2+size_t(u16(t+ifd0,le))*12;
    unsigned ifd1=u32(next,le);
    if(!ifd1)return;
    put32(next,0,le);
    if(options.scale!=1||!ifd_fits(ifd1,length,t,le))return;
    uint8_t *offsetEntry=nullptr,*sizeEntry=nullptr;
    unsigned count=u16(t+ifd1,le);
    for(unsigned i=0;i<count;++i) {
        uint8_t* entry=t+ifd1+2+i*12;
        if(u16(entry+2,le)!=4||u32(entry+4,le)!=1)continue;
        if(u16(entry,le)==0x201)offsetEntry=entry+8;
        if(u16(entry,le)==0x202)sizeEntry=entry+8;
    }
    if(!offsetEntry||!sizeEntry)return;
    unsigned offset=u32(offsetEntry,le),bytes=u32(sizeEntry,le);
    if(offset<ifd1+6+size_t(count)*12||offset>length||bytes<4||bytes!=length-offset)return;
    std::unique_ptr<State> thumb(new State);
    if(!grade_thumbnail(thumb.get(),t+offset,bytes,lut,options.strength,options.quality))return;
    size_t prefix=6+offset;
    if(thumb->memoryJpegSize>65533-prefix)return;
    put32(next,ifd1,le);
    put32(sizeEntry,thumb->memoryJpegSize,le);
    s->markerBuffer.assign(m->data,m->data+prefix);
    s->markerBuffer.insert(s->markerBuffer.end(),thumb->memoryJpeg,thumb->memoryJpeg+thumb->memoryJpegSize);
}

void copy_markers(State* s,const Lut* lut,const FileOptions& options) {
    for(jpeg_saved_marker_ptr m=s->d.marker_list;m;m=m->next) {
        if(options.cameraMetadata) {
            // MPF offsets address appended original-colour images absent
            // from the re-encode. Other APP2 data (including ICC) is copied.
            if(marker_is(m,2,"MPF\0",4)||marker_is(m,0,"JFIF\0",5)||
               marker_is(m,0,"JFXX\0",5)||marker_is(m,14,"Adobe",5))continue;
        } else if(m->marker==JPEG_APP0 || m->marker==JPEG_APP0+14)continue;
        if(exif_marker(m)) {
            uint8_t* t=m->data+6;size_t len=m->data_length-6;
            bool le=t[0]=='I' && t[1]=='I';
            if((le || (t[0]=='M' && t[1]=='M')) && u16(t+2,le)==42)
                dimensions(t,len,u32(t+4,le),le,s->c.image_width,s->c.image_height,false,!options.cameraMetadata);
            if(options.cameraMetadata) {
                s->markerBuffer.clear();
                prepare_exif_thumbnail(s,lut,options,m);
                if(!s->markerBuffer.empty()) {
                    jpeg_write_marker(&s->c,m->marker,s->markerBuffer.data(),s->markerBuffer.size());
                    continue;
                }
            }
        }
        jpeg_write_marker(&s->c,m->marker,m->data,m->data_length);
    }
}

int review_y(int y,int imageHeight,int reviewHeight) {
    return (2*y+1)*imageHeight/(2*reviewHeight);
}
void review_rows(const FileReview& review,const uint8_t* rows,int count,int first,
                 int width,int height,size_t stride,int& next) {
    if(!review.pixels)return;
    while(next<review.height) {
        int y=review_y(next,height,review.height)-first;
        if(y>=count)return;
        const uint8_t* src=rows+size_t(y)*stride;
        uint8_t* dst=review.pixels+size_t(next++)*review.stride;
        for(int x=0;x<review.width;++x,dst+=4) {
            const uint8_t* rgb=src+size_t((2*x+1)*width/(2*review.width))*3;
            dst[0]=rgb[0];dst[1]=rgb[1];dst[2]=rgb[2];dst[3]=255;
        }
    }
}
double thread_cpu_ms() {
    timespec t;if(clock_gettime(CLOCK_THREAD_CPUTIME_ID,&t))return 0;
    return t.tv_sec*1000.0+t.tv_nsec/1000000.0;
}
// Each longjmp remains inside this trivial frame, including on worker threads.
// The caller can then unwind C++ ownership and join the other pipeline stages.
int decode_rows(State* s,uint8_t* pixels,int batch,size_t stride,Stats& stats) {
    if(setjmp(s->de.jump))throw std::runtime_error(std::string("JPEG decode: ")+s->de.message);
    const double wall=milliseconds(),cpu=thread_cpu_ms();
    JSAMPROW rows[256];for(int i=0;i<batch;i++)rows[i]=pixels+stride*i;
    int count=0;
    while(count<batch && s->d.output_scanline<s->d.output_height) {
        int n=jpeg_read_scanlines(&s->d,rows+count,batch-count);
        if(n<=0)throw std::runtime_error("JPEG decoder made no progress");count+=n;
    }
    stats.decode+=milliseconds()-wall;stats.decodeCpu+=thread_cpu_ms()-cpu;return count;
}
void encode_rows(State* s,uint8_t* pixels,int count,size_t stride,Stats& stats) {
    if(setjmp(s->ce.jump))throw std::runtime_error(std::string("JPEG encode: ")+s->ce.message);
    const double wall=milliseconds(),cpu=thread_cpu_ms();
    JSAMPROW rows[256];for(int i=0;i<count;i++)rows[i]=pixels+stride*i;
    int written=0;
    while(written<count) {
        int n=jpeg_write_scanlines(&s->c,rows+written,count-written);
        if(n<=0)throw std::runtime_error("JPEG encoder made no progress");written+=n;
    }
    stats.encode+=milliseconds()-wall;stats.encodeCpu+=thread_cpu_ms()-cpu;
}
// Three stages own distinct row slots. The four-slot ring bounds memory to
// 4 * width * 3 * batch; ordering is preserved without copying RGB buffers.
class Pipeline {
    State* s;const Lut* lut;Pool& pool;Stats& stats;int batch;size_t stride;int strength;
    pthread_mutex_t mutex;pthread_cond_t ready;pthread_t decoder,colour;
    bool decoderStarted=false,colourStarted=false,cancelled=false;
    int phase[4]={0,0,0,0},counts[4]={0,0,0,0};std::string error;
    static void* decode_entry(void* arg){static_cast<Pipeline*>(arg)->decode();return nullptr;}
    static void* colour_entry(void* arg){static_cast<Pipeline*>(arg)->colourise();return nullptr;}
    uint8_t* pixels(int slot){return s->rows+size_t(slot)*stride*batch;}
    bool await(int slot,int value) {
        pthread_mutex_lock(&mutex);
        while(!cancelled && phase[slot]!=value)pthread_cond_wait(&ready,&mutex);
        bool ok=!cancelled;pthread_mutex_unlock(&mutex);return ok;
    }
    void publish(int slot,int value) {
        pthread_mutex_lock(&mutex);phase[slot]=value;pthread_cond_broadcast(&ready);pthread_mutex_unlock(&mutex);
    }
    void failed(const char* message) {
        pthread_mutex_lock(&mutex);if(error.empty())error=message;cancelled=true;pthread_cond_broadcast(&ready);pthread_mutex_unlock(&mutex);
    }
    void decode() {
        try {for(int row=0,index=0;row<stats.height;index++) {
            int slot=index%4;if(!await(slot,0))return;
            counts[slot]=decode_rows(s,pixels(slot),batch,stride,stats);
            row+=counts[slot];publish(slot,1);
        }}catch(const std::exception& e){failed(e.what());}catch(...){failed("decoder thread failed");}
    }
    void colourise() {
        try {for(int row=0,index=0;row<stats.height;index++) {
            int slot=index%4;if(!await(slot,1))return;int count=counts[slot];
            if(lut){double t=milliseconds();pool.run(*lut,pixels(slot),stats.width,count,stride,strength);stats.lut+=milliseconds()-t;}
            row+=count;publish(slot,2);
        }}catch(const std::exception& e){failed(e.what());}catch(...){failed("LUT thread failed");}
    }
public:
    Pipeline(State* s,const Lut* lut,Pool& pool,Stats& stats,int batch,size_t stride,int strength)
        :s(s),lut(lut),pool(pool),stats(stats),batch(batch),stride(stride),strength(strength){pthread_mutex_init(&mutex,nullptr);pthread_cond_init(&ready,nullptr);}
    ~Pipeline(){
        pthread_mutex_lock(&mutex);cancelled=true;pthread_cond_broadcast(&ready);pthread_mutex_unlock(&mutex);
        if(decoderStarted)pthread_join(decoder,nullptr);if(colourStarted)pthread_join(colour,nullptr);
        pthread_cond_destroy(&ready);pthread_mutex_destroy(&mutex);
    }
    void run(){
        if(pthread_create(&decoder,nullptr,decode_entry,this))throw std::runtime_error("cannot start JPEG decoder thread");decoderStarted=true;
        if(pthread_create(&colour,nullptr,colour_entry,this))throw std::runtime_error("cannot start LUT pipeline thread");colourStarted=true;
        for(int row=0,index=0;row<stats.height;index++) {
            int slot=index%4;if(!await(slot,2))throw std::runtime_error(error);
            int count=counts[slot];encode_rows(s,pixels(slot),count,stride,stats);row+=count;publish(slot,0);
        }
    }
};

}

Stats process_file(const std::string& input,const std::string& output,const Lut* lut,
                   Pool& pool,int scale,int quality,int batch,bool pipeline) {
    FileOptions options;
    options.scale=scale;options.quality=quality;options.batch=batch;options.pipeline=pipeline;
    return process_file(input,output,lut,pool,options);
}

Stats process_file(const std::string& input,const std::string& output,const Lut* lut,
                   Pool& pool,const FileOptions& options) {
    const int scale=options.scale,quality=options.quality,batch=options.batch,strength=options.strength;
    const bool pipeline=options.pipeline;
    for(const FileReview* review:{&options.originalReview,&options.gradedReview}) {
        if(review->pixels && (pipeline||review->width<1||review->height<1||review->width>2048||
           review->height>2048||review->stride<size_t(review->width)*4))
            throw std::runtime_error("invalid file review buffer");
    }
    if(strength<0||strength>100)throw std::runtime_error("invalid LUT strength");
    if(scale!=1 && scale!=2 && scale!=4) throw std::runtime_error("scale must be 1, 2 or 4");
    if(quality<1 || quality>100 || batch<1 || batch>256) throw std::runtime_error("invalid JPEG settings");
    if(lut && !lut->size()) throw std::runtime_error("no LUT");
    const double start=milliseconds();Stats result;result.workers=pool.workers();result.scale=scale;
    result.lutBytes=lut?lut->bytes():0;result.pipeline=pipeline;
    // Keep mutable codec state on the heap: automatic non-volatile state modified
    // after setjmp would otherwise become indeterminate after a libjpeg longjmp.
    std::unique_ptr<State> state(new State);State* s=state.get();s->output=output;
    if(setjmp(s->de.jump)) throw std::runtime_error(std::string("JPEG decode: ")+s->de.message);
    if(setjmp(s->ce.jump)) throw std::runtime_error(std::string("JPEG encode: ")+s->ce.message);
    double t=milliseconds();
    s->in=fopen(input.c_str(),"rb");if(!s->in) throw std::runtime_error("cannot open input");
    if(setvbuf(s->in,s->inputBuffer,_IOFBF,sizeof(s->inputBuffer)))throw std::runtime_error("input buffering failed");
    jpeg_create_decompress(&s->d);s->dr=true;
    for(int i=0;i<16;++i) jpeg_save_markers(&s->d,JPEG_APP0+i,65535);
    jpeg_save_markers(&s->d,JPEG_COM,65535);
    jpeg_stdio_src(&s->d,s->in);s->d.client_data=s;
    s->fill=s->d.src->fill_input_buffer;s->d.src->fill_input_buffer=timed_read;
    jpeg_read_header(&s->d,TRUE);
    if(s->d.image_width>10000 || s->d.image_height>10000 || size_t(s->d.image_width)*s->d.image_height>32000000 || s->d.num_components!=3)
        throw std::runtime_error("expected 3-channel JPEG <=32MP and <=10000px per side");
    if(s->d.progressive_mode || (options.cameraMetadata && jpeg_has_multiple_scans(&s->d)))
        throw std::runtime_error("JPEG requires coefficient buffers; use baseline camera JPEG");
    s->d.scale_num=1;s->d.scale_denom=scale;s->d.out_color_space=JCS_RGB;
    jpeg_start_decompress(&s->d);
    result.width=s->d.output_width;result.height=s->d.output_height;
    result.decode+=milliseconds()-t;
    int fd=open(output.c_str(),O_WRONLY|O_CREAT|O_EXCL,0600);
    if(fd<0) throw std::runtime_error("output must be a new writable file");
    s->owned=true;s->out=fdopen(fd,"wb");if(!s->out) {close(fd);throw std::runtime_error("fdopen failed");}
    if(setvbuf(s->out,s->outputBuffer,_IOFBF,sizeof(s->outputBuffer)))throw std::runtime_error("output buffering failed");
    t=milliseconds();
    jpeg_create_compress(&s->c);s->cr=true;jpeg_stdio_dest(&s->c,s->out);s->c.client_data=s;
    s->empty=s->c.dest->empty_output_buffer;s->c.dest->empty_output_buffer=timed_write;
    s->finishDestination=s->c.dest->term_destination;s->c.dest->term_destination=timed_finish_destination;
    s->c.image_width=result.width;s->c.image_height=result.height;s->c.input_components=3;s->c.in_color_space=JCS_RGB;
    jpeg_set_defaults(&s->c);jpeg_set_quality(&s->c,quality,TRUE);
    if(options.cameraMetadata) {
        for(jpeg_saved_marker_ptr m=s->d.marker_list;m;m=m->next)
            if(exif_marker(m)){s->c.write_JFIF_header=FALSE;break;}
        if(s->d.jpeg_color_space==JCS_YCbCr) {
            for(int c=0;c<3;++c) {
                s->c.comp_info[c].h_samp_factor=s->d.comp_info[c].h_samp_factor;
                s->c.comp_info[c].v_samp_factor=s->d.comp_info[c].v_samp_factor;
            }
        }
    }
    jpeg_start_compress(&s->c,TRUE);copy_markers(s,lut,options);
    result.encode+=milliseconds()-t;
    const size_t stride=size_t(result.width)*3;
    result.rowBytes=stride*batch*(pipeline?4:1);s->rows=static_cast<uint8_t*>(malloc(result.rowBytes));
    if(!s->rows) throw std::runtime_error("row allocation failed");
    if(pipeline) {Pipeline pipe(s,lut,pool,result,batch,stride,strength);pipe.run();}
    else {
        int originalY=0,gradedY=0;
        while(s->d.output_scanline<s->d.output_height) {
            const int first=s->d.output_scanline;
            int count=decode_rows(s,s->rows,batch,stride,result);
            review_rows(options.originalReview,s->rows,count,first,result.width,result.height,stride,originalY);
            if(lut){t=milliseconds();pool.run(*lut,s->rows,result.width,count,stride,strength);result.lut+=milliseconds()-t;}
            review_rows(options.gradedReview,s->rows,count,first,result.width,result.height,stride,gradedY);
            encode_rows(s,s->rows,count,stride,result);
        }
    }
    if(setjmp(s->de.jump))throw std::runtime_error(std::string("JPEG decode: ")+s->de.message);
    if(setjmp(s->ce.jump))throw std::runtime_error(std::string("JPEG encode: ")+s->ce.message);
    t=milliseconds();jpeg_finish_decompress(&s->d);result.decode+=milliseconds()-t;
    t=milliseconds();jpeg_finish_compress(&s->c);result.encode+=milliseconds()-t;
    t=milliseconds();
    if(fflush(s->out)) throw std::runtime_error("output flush failed");
    if(fsync(fileno(s->out))) {
        result.syncError=errno;
        if(options.requireSync || (errno!=EINVAL && errno!=ENOSYS && errno!=EOPNOTSUPP)) throw std::runtime_error("output sync failed");
    }
    int status=fclose(s->out);s->out=nullptr;if(status) throw std::runtime_error("output close failed");
    fclose(s->in);s->in=nullptr;
    jpeg_destroy_decompress(&s->d);s->dr=false;jpeg_destroy_compress(&s->c);s->cr=false;
    free(s->rows);s->rows=nullptr;result.close=milliseconds()-t;
    s->success=true;result.readBuffer=s->readBuffer;result.writeBuffer=s->writeBuffer;result.total=milliseconds()-start;return result;
}

void process_preview(const uint8_t* data,size_t length,const Lut& lut,
                    Pool& pool,int& width,int& height,Stats& result,std::vector<uint8_t>& rgb) {
    if(!data || !length || length>2*1024*1024) throw std::runtime_error("invalid preview JPEG length");
    const double start=milliseconds();std::unique_ptr<State> state(new State);State* s=state.get();
    if(setjmp(s->de.jump)) throw std::runtime_error(std::string("preview JPEG: ")+s->de.message);
    jpeg_create_decompress(&s->d);s->dr=true;
    double t=milliseconds();jpeg_mem_src(&s->d,data,length);jpeg_read_header(&s->d,TRUE);
    if(s->d.num_components!=3 || !s->d.image_width || !s->d.image_height ||
       size_t(s->d.image_width)*s->d.image_height>1280*720)
        throw std::runtime_error("preview must be a 3-channel JPEG <=921600 pixels");
    s->d.out_color_space=JCS_RGB;jpeg_start_decompress(&s->d);
    width=s->d.output_width;height=s->d.output_height;size_t stride=size_t(width)*3;
    rgb.resize(stride*height);
    while(s->d.output_scanline<s->d.output_height) {
        JSAMPROW row=rgb.data()+stride*s->d.output_scanline;
        if(jpeg_read_scanlines(&s->d,&row,1)!=1) throw std::runtime_error("preview decode stalled");
    }
    jpeg_finish_decompress(&s->d);result.decode=milliseconds()-t;
    t=milliseconds();pool.run(lut,rgb.data(),width,height,stride);result.lut=milliseconds()-t;
    result.width=width;result.height=height;result.workers=pool.workers();
    result.rowBytes=stride*height;result.lutBytes=lut.bytes();result.total=milliseconds()-start;
}
}
