// Probe bridge to the device library inspected on A6300 firmware.
// The Java OptimizedImage retains ownership throughout every call.
#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <dlfcn.h>
#include <algorithm>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <sstream>
#include <stdexcept>
#include <vector>
#include <cstdio>
#include <fcntl.h>
#include <pthread.h>
#include <unistd.h>
#include <cerrno>
#include <memory>
#include "uyvy.hpp"
#include "uyvy_layout.hpp"
#include "device_memory_span.hpp"
#include "device_memory_api.hpp"
#include "device_memory_descriptor.hpp"
#include "device_memory_mapping.hpp"
namespace {
void* library(){static void* lib=dlopen("libcameraseq.so",RTLD_NOW);if(!lib)throw std::runtime_error("libcameraseq unavailable");return lib;}
template<class T>T symbol(const char* name){void* p=dlsym(library(),name);if(!p)throw std::runtime_error("required device-memory symbol unavailable");return reinterpret_cast<T>(p);}
void* memory(JNIEnv* e,jobject image){
    jclass c=e->FindClass("com/sony/scalar/graphics/OptimizedImage");
    if(!c||!image||!e->IsInstanceOf(image,c))throw std::runtime_error("expected live OptimizedImage");
    jfieldID f=e->GetFieldID(c,"mNativeMemory","I");if(!f)throw std::runtime_error("native memory field missing");
    uintptr_t p=static_cast<uint32_t>(e->GetIntField(image,f));if(!p||p%4)throw std::runtime_error("invalid native memory handle");return reinterpret_cast<void*>(p);
}
const char* property(void* m,const char* key){return symbol<const char*(*)(void*,const char*)>("_ZN6scalar18DeviceMemoryDiadem11getPropertyEPKc")(m,key);}
unsigned number(void* m,const char* key){const char* p=property(m,key);if(!p)throw std::runtime_error("missing device property");char* end=nullptr;unsigned long n=strtoul(p,&end,0);if(!end||*end||n>0xffffffffUL)throw std::runtime_error("invalid device property");return unsigned(n);}
unsigned memorySpan(void* m,unsigned& address){
    unsigned size=0;
    auto modern=reinterpret_cast<sl::PhysicalMemoryInfo>(dlsym(library(),"_ZN6scalar18DeviceMemoryDiadem21getPhysicalMemoryInfoERjS1_"));
    sl::imageMemorySpan(m,modern,symbol<sl::MemoryProperty>("_ZN6scalar18DeviceMemoryDiadem11getPropertyEPKc"),address,size);
    return size;
}
// Everything the LUT relies on, read before mapping. Each Sony property is
// parsed at once: getProperty reuses one static buffer.
sl::ImageDescriptor describe(JNIEnv* e,jobject image){
    void* m=memory(e,image);
    sl::ImageDescriptor d;
    d.handle=static_cast<uint32_t>(reinterpret_cast<uintptr_t>(m));
    d.span=memorySpan(m,d.address);
    d.reported=number(m,"memory-size");
    d.canvasWidth=number(m,"image-canvas-width");d.canvasHeight=number(m,"image-canvas-height");
    d.width=number(m,"image-target-width");d.height=number(m,"image-target-height");
    d.x=number(m,"image-target-x-offset");d.y=number(m,"image-target-y-offset");
    d.offset=number(m,"image-data-offset");
    return d;
}
// Light LUT sub-stage trace: the last stage stays readable while a worker is
// stuck (deviceLutStage), and two milestones are published durably through
// Native.lutStage so a process that dies mid-LUT still leaves them on SD.
enum LutStage {LUT_IDLE,LUT_DESCRIBED,LUT_MAPPED,LUT_GRADED,LUT_UNMAPPED,LUT_DONE,LUT_FAILED};
const char* const lutStageNames[]={"idle","described","mapped","graded","unmapped","done","failed"};
volatile int lutStageCode=LUT_IDLE;
volatile double lutStageAt=0;
void lutStage(JNIEnv* e,jclass owner,LutStage stage,const std::string& detail=std::string()){
    lutStageCode=stage;lutStageAt=sl::milliseconds();
    if(!owner||detail.empty())return;
    jmethodID publish=e->GetStaticMethodID(owner,"lutStage","(Ljava/lang/String;Ljava/lang/String;)V");
    if(!publish){e->ExceptionClear();return;}
    jstring name=e->NewStringUTF(lutStageNames[stage]),text=e->NewStringUTF(detail.c_str());
    if(name&&text)e->CallStaticVoidMethod(owner,publish,name,text);
    if(e->ExceptionCheck())e->ExceptionClear(); // diagnostics never fail the LUT
    if(name)e->DeleteLocalRef(name);
    if(text)e->DeleteLocalRef(text);
}
sl::UyvyLayout uyvyLayout(void* m,unsigned span){
    return sl::UyvyLayout(number(m,"image-canvas-width"),number(m,"image-canvas-height"),
        number(m,"image-target-width"),number(m,"image-target-height"),number(m,"image-target-x-offset"),
        number(m,"image-target-y-offset"),number(m,"image-data-offset"),span);
}
// Second read right before mapping: the image still has the handle, the
// physical start and the span recorded in the validated descriptor. Only
// that snapshot's span is mapped.
const sl::ImageDescriptor& reread(void* m,const sl::ImageDescriptor& validated){
    unsigned address=0;
    const unsigned span=memorySpan(m,address);
    sl::confirmSnapshot(validated,static_cast<uint32_t>(reinterpret_cast<uintptr_t>(m)),address,span);
    return validated;
}
void* mappingService(){
    void* util=symbol<void*(*)()>("_ZN6scalar13CameraSeqUtil11getInstanceEv")();
    if(!util)throw std::runtime_error("Sony image mapping service unavailable");
    return util;
}
class Mapping:public sl::SharedMapping {
public:
    Mapping(void* m,const sl::ImageDescriptor& validated):sl::SharedMapping(mappingService(),
        symbol<sl::MapShared>("_ZN6scalar13CameraSeqUtil15mapSharedMemoryEjjPPvS2_PjPi"),
        symbol<sl::UnmapShared>("_ZN6scalar13CameraSeqUtil17unmapSharedMemoryEPvji"),reread(m,validated)){}
};
void fail(JNIEnv* e,const char* msg){if(!e->ExceptionCheck())e->ThrowNew(e->FindClass("java/lang/IllegalStateException"),msg);}
struct CachedLut {sl::Lut lut;sl::YuvLutTable table;sl::FastYuvTable fastTable;int workers;std::string loadInfo;
    explicit CachedLut(size_t budget):table(budget){}
};
// Cache failures use the authoritative text parser and are explicitly recorded.
CachedLut* prepareLut(const std::string& path,const std::string& cache,const std::string& id,int workers,int cacheMiB=32){
    if(workers<1||workers>4)throw std::runtime_error("invalid cache worker count");
    if(cacheMiB<1||cacheMiB>32)throw std::runtime_error("invalid cache memory budget");
    double start=sl::milliseconds(),readMs=0,parseMs=0,writeMs=0,at;
    bool hit=false;const char* state=cache.empty()?"disabled":"rebuilt";
    std::unique_ptr<CachedLut> c(new CachedLut(size_t(cacheMiB)*1024*1024));c->workers=workers;
    if(!cache.empty()){
        at=sl::milliseconds();try{c->lut.loadCompiled(cache,id);hit=true;state="hit";}
        catch(const std::exception& x){__android_log_print(ANDROID_LOG_INFO,"SonyLutLoad","cache_rebuild: %s",x.what());}
        readMs=sl::milliseconds()-at;
    }
    if(!hit){
        at=sl::milliseconds();c->lut.load(path);parseMs=sl::milliseconds()-at;
        if(!cache.empty()){
            at=sl::milliseconds();try{c->lut.saveCompiled(cache,id);}
            catch(const std::exception& x){state="write_failed";__android_log_print(ANDROID_LOG_WARN,"SonyLutLoad","cache_write_failed: %s",x.what());}
            writeMs=sl::milliseconds()-at;
        }
    }
    at=sl::milliseconds();c->table.init();double tableMs=sl::milliseconds()-at;
    std::ostringstream info;info<<"{\"cache\":\""<<state<<"\",\"lut_size\":"<<c->lut.size()
        <<",\"binary_read_ms\":"<<readMs<<",\"text_parse_ms\":"<<parseMs<<",\"binary_write_ms\":"<<writeMs
        <<",\"cache_budget_mib\":"<<cacheMiB<<",\"table_init_ms\":"<<tableMs<<",\"native_prepare_ms\":"<<(sl::milliseconds()-start)<<"}";
    c->loadInfo=info.str();return c.release();
}
struct ReviewBitmap {
    JNIEnv* env;
    jobject bitmap;
    sl::PreviewTarget target{nullptr,0,0,0};

    ReviewBitmap(JNIEnv* env,jobject bitmap):env(env),bitmap(bitmap) {
        if(!bitmap)return;
        AndroidBitmapInfo info;
        if(AndroidBitmap_getInfo(env,bitmap,&info)||info.format!=ANDROID_BITMAP_FORMAT_RGBA_8888
                ||info.width>1024||info.height>1024)
            throw std::runtime_error("invalid review bitmap");
        void* pixels=nullptr;
        if(AndroidBitmap_lockPixels(env,bitmap,&pixels))throw std::runtime_error("cannot lock review bitmap");
        target=sl::PreviewTarget{static_cast<uint8_t*>(pixels),int(info.width),int(info.height),info.stride};
    }
    ~ReviewBitmap(){if(target.rgba)AndroidBitmap_unlockPixels(env,bitmap);}
    void histogram(int step,jintArray output) const {
        if(!output)return;
        if(!target.rgba||env->GetArrayLength(output)!=128)throw std::runtime_error("invalid review histogram");
        jint bins[128]={0};
        sl::review_histogram(target,step,bins);
        env->SetIntArrayRegion(output,0,128,bins);
    }
private:
    ReviewBitmap(const ReviewBitmap&);
    ReviewBitmap& operator=(const ReviewBitmap&);
};

std::string sanitizeJson(const std::string& raw,size_t limit){
    std::string out;out.reserve(std::min(raw.size(),limit));
    bool space=true;
    for(size_t i=0;i<raw.size()&&out.size()<limit;i++){
        unsigned char c=static_cast<unsigned char>(raw[i]);
        if(c<0x20||c>=0x7f||c=='"'||c=='\\')c=' ';
        if(c==' '){if(!space){out.push_back(' ');space=true;}}
        else{out.push_back(char(c));space=false;}
    }
    if(!out.empty()&&out.back()==' ')out.pop_back();
    return out;
}
pthread_once_t cpuInfoOnce=PTHREAD_ONCE_INIT;
std::string* cachedCpuInfoJson=nullptr;
void initCpuInfo(){
    int cores=0;
    std::string features,hw,cpu,part,arch;
    FILE* f=fopen("/proc/cpuinfo","rb");
    if(f){
        char line[512];
        while(fgets(line,sizeof(line),f)){
            char* colon=strchr(line,':');
            if(!colon)continue;
            std::string key(line,colon);
            while(!key.empty()&&(key.back()==' '||key.back()=='\t'))key.pop_back();
            const char* valStart=colon+1;
            while(*valStart==' '||*valStart=='\t')valStart++;
            std::string val=sanitizeJson(valStart,160);
            if(key=="processor")cores++;
            else if(features.empty()&&(key=="Features"||key=="flags"))features=sanitizeJson(val,128);
            else if(hw.empty()&&key=="Hardware")hw=sanitizeJson(val,64);
            else if(cpu.empty()&&(key=="Processor"||key=="model name"))cpu=sanitizeJson(val,64);
            else if(part.empty()&&key=="CPU part")part=sanitizeJson(val,16);
            else if(arch.empty()&&key=="CPU architecture")arch=sanitizeJson(val,16);
        }
        fclose(f);
    }
    if(cores<=0){
        long n=sysconf(_SC_NPROCESSORS_ONLN);
        cores=n>0?int(n):1;
    }
    if(!part.empty()){
        if(!cpu.empty())cpu+=" ";
        cpu+="part="+part;
    }
    if(!arch.empty()){
        if(!cpu.empty())cpu+=" ";
        cpu+="arch="+arch;
    }
    cpu=sanitizeJson(cpu,80);
    std::ostringstream js;
    js<<"{\"cores\":"<<cores<<",\"features\":\""<<features<<"\",\"hw\":\""<<hw<<"\",\"cpu\":\""<<cpu<<"\"}";
    cachedCpuInfoJson=new std::string(js.str());
}
const std::string& cpuInfoJson(){
    pthread_once(&cpuInfoOnce,initCpuInfo);
    return *cachedCpuInfoJson;
}
void appendFixed1(std::ostringstream& out,double value){
    char buf[32];snprintf(buf,sizeof(buf),"%.1f",value);out<<buf;
}

std::string applyImage(JNIEnv* e,jobject image,const sl::Lut& lut,sl::YuvLutTable* table,int workers,
        const sl::PreviewTarget* preview=nullptr,const sl::PreviewTarget* source=nullptr,
        int cropWidth=0,int cropHeight=0,const std::string& expected=std::string(),jclass owner=nullptr,
        sl::FastYuvTable* fastTable=nullptr,const sl::PreviewHistogram* histogram=nullptr){
    double callStart=sl::milliseconds();
    void* m=memory(e,image);
    unsigned w,h;
    double elapsed,prepare=0,properties=0,mapTime=0,unmapStart=0;
    sl::UyvyProfile profile;
    // A LUT whose changes do not fit the fast table is graded losslessly.
    const bool useFast=fastTable!=nullptr&&fastTable->suits(lut);
    sl::YuvLutTable* activeTable=useFast?nullptr:table;
    size_t entriesBefore=activeTable?activeTable->populatedEntries():0,entriesPrepared=0;
    size_t fastKeysBefore=useFast?fastTable->populatedKeys():0;
    // Check the descriptor before mapping: the buffer written below is the
    // one validated after develop or pre-scale, with the same layout bounds.
    const sl::ImageDescriptor descriptor=describe(e,image);
    descriptor.expect(expected);
    const sl::UyvyLayout layout=descriptor.layout(descriptor.width,descriptor.height);
    lutStage(e,owner,LUT_DESCRIBED);
    {
        Mapping map(m,descriptor);mapTime=sl::milliseconds()-callStart;
        lutStage(e,owner,LUT_MAPPED,"desc="+descriptor.token()+" checked="+(expected.empty()?"layout":"descriptor"));
        const sl::UyvyRegion bounds{0,0,int(layout.width),int(layout.height)};
        const sl::UyvyRegion visible=cropWidth>0
            ?sl::UyvyRegion::centered(bounds.width,bounds.height,cropWidth,cropHeight):bounds;
        // Only review sampling uses the crop. The store receives every graded target pixel.
        w=layout.width;h=layout.height;
        size_t stride=layout.stride,first=layout.first;
        properties=sl::milliseconds()-callStart-mapTime;
        double start=sl::milliseconds();
        if(useFast){
            fastTable->init();
        }else if(activeTable){
            activeTable->prepare(lut,static_cast<uint8_t*>(map.data)+first,w,h,stride,workers);
            prepare=sl::milliseconds()-start;
        }
        entriesPrepared=activeTable?activeTable->populatedEntries():0;
        sl::apply_uyvy(lut,static_cast<uint8_t*>(map.data)+first,w,h,stride,workers,true,activeTable,preview,source,&visible,&profile,useFast?fastTable:nullptr,histogram);
        elapsed=sl::milliseconds()-start;
        std::ostringstream graded;graded<<"lut_ms="<<int(elapsed)<<" workers="<<workers<<" mode="<<(useFast?"fast_delta128x128x64":"lossless");
        lutStage(e,owner,LUT_GRADED,graded.str());
        unmapStart=sl::milliseconds();
    }
    lutStage(e,owner,LUT_UNMAPPED);
    double unmapTime=sl::milliseconds()-unmapStart;
    const double sameUvPct=profile.pairs?100.0*double(profile.sameUv)/double(profile.pairs):0.0;
    std::ostringstream out;
    out<<"{\"mode\":\""<<(useFast?"fast_delta128x128x64":"lossless")
        <<"\",\"fast_table_keys_before\":"<<fastKeysBefore
        <<",\"fast_table_keys\":"<<(useFast?fastTable->populatedKeys():0)
        <<",\"fast_table_bytes\":"<<(useFast?fastTable->residentBytes():0)
        <<",\"lut_size\":"<<lut.size()<<",\"lut_ms\":"<<elapsed<<",\"properties_ms\":"<<properties
        <<",\"map_ms\":"<<mapTime<<",\"unmap_ms\":"<<unmapTime<<",\"table_prepare_ms\":"<<prepare
        <<",\"table_resident_bytes\":"<<(activeTable?activeTable->residentBytes():0)
        <<",\"cache_page_bytes\":"<<(activeTable?activeTable->pageBytes():0)
        <<",\"cache_evicted_pages\":"<<(activeTable?activeTable->evictedPages():0)
        <<",\"cache_sampled_pairs\":"<<(activeTable?activeTable->sampledPairs():0)
        <<",\"table_entries_before\":"<<entriesBefore
        <<",\"table_entries_reused\":"<<entriesPrepared
        <<",\"table_entries\":"<<(activeTable?activeTable->populatedEntries():0)
        <<",\"table_entry_bytes\":"<<(activeTable?size_t(sl::YuvLutTable::ENTRY_BYTES):size_t(0))
        <<",\"table_fills\":"<<profile.fills<<",\"uncached_pairs\":"<<profile.uncached
        <<",\"table_fill_sum_ms\":";appendFixed1(out,profile.fillSumMs);
    out<<",\"workers\":"<<workers<<",\"width\":"<<w<<",\"height\":"<<h
        <<",\"copy_in_ms\":";appendFixed1(out,profile.copyInMaxMs);
    out<<",\"copy_in_sum_ms\":";appendFixed1(out,profile.copyInSumMs);
    out<<",\"grade_ms\":";appendFixed1(out,profile.gradeMaxMs);
    out<<",\"grade_sum_ms\":";appendFixed1(out,profile.gradeSumMs);
    out<<",\"copy_out_ms\":";appendFixed1(out,profile.copyOutMaxMs);
    out<<",\"copy_out_sum_ms\":";appendFixed1(out,profile.copyOutSumMs);
    out<<",\"preview_ms\":";appendFixed1(out,profile.previewMaxMs);
    out<<",\"preview_sum_ms\":";appendFixed1(out,profile.previewSumMs);
    out<<",\"worker_ms\":";appendFixed1(out,profile.workerMaxMs);
    out<<",\"worker_sum_ms\":";appendFixed1(out,profile.workerSumMs);
    out<<",\"pairs\":"<<profile.pairs
        <<",\"same_uv\":"<<profile.sameUv<<",\"same_uv_pct\":";appendFixed1(out,sameUvPct);
    out<<",\"cpu\":"<<cpuInfoJson()<<"}";
    return out.str();
}
}
extern "C" JNIEXPORT jstring JNICALL Java_io_github_englandlobster_lutcamera_Native_devicePreflight(JNIEnv* e,jclass){
    try{
        jclass image=e->FindClass("com/sony/scalar/graphics/OptimizedImage");
        if(!image)return nullptr;
        jfieldID field=e->GetFieldID(image,"mNativeMemory","I");
        e->DeleteLocalRef(image);
        if(!field)return nullptr;
        // Resolve only: do not invoke camera services or touch physical memory.
        bool modern=sl::checkDeviceMemoryApi([](const char* name)->void*{return dlsym(library(),name);});
        return e->NewStringUTF(modern?"physical_memory_info":"legacy_memory_properties");
    }catch(const std::exception& x){fail(e,x.what());return nullptr;}
}
extern "C" JNIEXPORT jstring JNICALL Java_io_github_englandlobster_lutcamera_Native_deviceLut(JNIEnv* e,jclass,jobject image,jstring cube,jint workers){
    try{
        const char* p=e->GetStringUTFChars(cube,nullptr);if(!p)return nullptr;std::string path(p);e->ReleaseStringUTFChars(cube,p);
        sl::Lut lut;lut.load(path);return e->NewStringUTF(applyImage(e,image,lut,nullptr,workers).c_str());
    }catch(const std::exception& x){fail(e,x.what());return nullptr;}
}
extern "C" JNIEXPORT jlong JNICALL Java_io_github_englandlobster_lutcamera_Native_prepareDeviceLut(JNIEnv* e,jclass,jstring cube,jint workers){
    try{const char* p=e->GetStringUTFChars(cube,nullptr);if(!p)return 0;std::string path(p);e->ReleaseStringUTFChars(cube,p);
        return reinterpret_cast<jlong>(prepareLut(path,"","",workers));
    }catch(const std::exception& x){fail(e,x.what());return 0;}
}
extern "C" JNIEXPORT jlong JNICALL Java_io_github_englandlobster_lutcamera_Native_prepareDeviceLutCompiled(JNIEnv* e,jclass,jstring cube,jstring bin,jstring digest,jint workers){
    try{
        const char* p=e->GetStringUTFChars(cube,nullptr);if(!p)return 0;std::string path(p);e->ReleaseStringUTFChars(cube,p);
        p=e->GetStringUTFChars(bin,nullptr);if(!p)return 0;std::string cache(p);e->ReleaseStringUTFChars(bin,p);
        p=e->GetStringUTFChars(digest,nullptr);if(!p)return 0;std::string id(p);e->ReleaseStringUTFChars(digest,p);
        return reinterpret_cast<jlong>(prepareLut(path,cache,id,workers));
    }catch(const std::exception& x){fail(e,x.what());return 0;}
}
extern "C" JNIEXPORT jlong JNICALL Java_io_github_englandlobster_lutcamera_Native_prepareDeviceLutBudget(JNIEnv* e,jclass,jstring cube,jstring bin,jstring digest,jint workers,jint cacheMiB){
    try{
        const char* p=e->GetStringUTFChars(cube,nullptr);if(!p)return 0;std::string path(p);e->ReleaseStringUTFChars(cube,p);
        p=e->GetStringUTFChars(bin,nullptr);if(!p)return 0;std::string cache(p);e->ReleaseStringUTFChars(bin,p);
        p=e->GetStringUTFChars(digest,nullptr);if(!p)return 0;std::string id(p);e->ReleaseStringUTFChars(digest,p);
        return reinterpret_cast<jlong>(prepareLut(path,cache,id,workers,cacheMiB));
    }catch(const std::exception& x){fail(e,x.what());return 0;}
}
extern "C" JNIEXPORT jstring JNICALL Java_io_github_englandlobster_lutcamera_Native_deviceLutLoadInfo(JNIEnv* e,jclass,jlong cache){
    if(!cache){fail(e,"missing prepared LUT");return nullptr;}
    return e->NewStringUTF(reinterpret_cast<CachedLut*>(cache)->loadInfo.c_str());
}
extern "C" JNIEXPORT void JNICALL Java_io_github_englandlobster_lutcamera_Native_releaseDeviceLut(JNIEnv*,jclass,jlong cache){delete reinterpret_cast<CachedLut*>(cache);}
extern "C" JNIEXPORT jstring JNICALL Java_io_github_englandlobster_lutcamera_Native_deviceLutCached(JNIEnv* e,jclass,jobject image,jlong cache){
    try{if(!cache)throw std::runtime_error("missing prepared LUT");CachedLut& c=*reinterpret_cast<CachedLut*>(cache);return e->NewStringUTF(applyImage(e,image,c.lut,&c.table,c.workers).c_str());}
    catch(const std::exception& x){fail(e,x.what());return nullptr;}
}
extern "C" JNIEXPORT jstring JNICALL Java_io_github_englandlobster_lutcamera_Native_deviceLutReviewRegion(
        JNIEnv* e,jclass owner,jobject image,jlong cache,jobject graded,jobject source,jint cropWidth,jint cropHeight,
        jint step,jintArray gradedBins,jintArray sourceBins,jstring descriptor,jboolean fastGrading){
    try {
        if(!cache)throw std::runtime_error("missing prepared LUT");
        if(gradedBins&&(!graded||e->GetArrayLength(gradedBins)!=128))throw std::runtime_error("invalid review histogram");
        if(sourceBins&&(!source||e->GetArrayLength(sourceBins)!=128))throw std::runtime_error("invalid review histogram");
        std::string expected;
        if(descriptor){const char* p=e->GetStringUTFChars(descriptor,nullptr);if(!p)return nullptr;expected=p;e->ReleaseStringUTFChars(descriptor,p);}
        CachedLut& c=*reinterpret_cast<CachedLut*>(cache);
        ReviewBitmap review(e,graded),reference(e,source);
        int gradedHist[128]={0},sourceHist[128]={0};
        sl::PreviewHistogram hist(step,gradedBins?gradedHist:nullptr,sourceBins?sourceHist:nullptr);
        std::string result=applyImage(e,image,c.lut,&c.table,c.workers,graded?&review.target:nullptr,
            source?&reference.target:nullptr,cropWidth,cropHeight,expected,owner,
            fastGrading?&c.fastTable:nullptr,(gradedBins||sourceBins)?&hist:nullptr);
        if(gradedBins){
            jint out[128];for(int i=0;i<128;i++)out[i]=jint(gradedHist[i]);
            e->SetIntArrayRegion(gradedBins,0,128,out);
        }
        if(sourceBins){
            jint out[128];for(int i=0;i<128;i++)out[i]=jint(sourceHist[i]);
            e->SetIntArrayRegion(sourceBins,0,128,out);
        }
        lutStage(e,nullptr,LUT_DONE);
        return e->NewStringUTF(result.c_str());
    }catch(const std::exception& x){lutStage(e,nullptr,LUT_FAILED);fail(e,x.what());return nullptr;}
}
extern "C" JNIEXPORT jstring JNICALL Java_io_github_englandlobster_lutcamera_Native_deviceLutStage(JNIEnv* e,jclass){
    const int code=lutStageCode;const double at=lutStageAt;
    std::ostringstream out;out<<"lut_stage="<<lutStageNames[code<0||code>LUT_FAILED?LUT_IDLE:code]
        <<" lut_stage_age_ms="<<(at>0?long(sl::milliseconds()-at):-1);
    return e->NewStringUTF(out.str().c_str());
}
extern "C" JNIEXPORT jstring JNICALL Java_io_github_englandlobster_lutcamera_Native_deviceDescriptor(
        JNIEnv* e,jclass,jobject image,jint width,jint height){
    try{
        const sl::ImageDescriptor d=describe(e,image);
        d.layout(unsigned(width),unsigned(height));
        return e->NewStringUTF(d.summary().c_str());
    }catch(const std::exception& x){fail(e,x.what());return nullptr;}
}
extern "C" JNIEXPORT void JNICALL Java_io_github_englandlobster_lutcamera_Native_devicePreview(
        JNIEnv* e,jclass,jobject image,jobject bitmap,jint cropWidth,jint cropHeight,jint step,jintArray bins){
    try {
        void* m=memory(e,image);
        // One snapshot for the bounds and the mapping, as for the LUT write.
        const sl::ImageDescriptor d=describe(e,image);
        Mapping map(m,d);
        const sl::UyvyLayout layout(d.canvasWidth,d.canvasHeight,d.width,d.height,d.x,d.y,d.offset,map.size);
        const sl::UyvyRegion visible=cropWidth>0
            ?sl::UyvyRegion::centered(layout.width,layout.height,cropWidth,cropHeight)
            :sl::UyvyRegion{0,0,int(layout.width),int(layout.height)};
        ReviewBitmap review(e,bitmap);
        const sl::PreviewTarget& target=review.target;
        const long cpus=sysconf(_SC_NPROCESSORS_ONLN);
        const int workers=std::min(4,std::max(1,cpus>0?int(cpus):1));
        sl::preview_uyvy(static_cast<const uint8_t*>(map.data)+layout.first+visible.offset(layout.stride),
            visible.width,visible.height,layout.stride,target.rgba,target.width,target.height,target.stride,workers);
        review.histogram(step,bins);
    }catch(const std::exception& x){fail(e,x.what());}
}
extern "C" JNIEXPORT void JNICALL Java_io_github_englandlobster_lutcamera_Native_negativeThumbnail(
        JNIEnv* e,jclass,jobject positive,jobject negative){
    try {
        if(!positive||!negative)throw std::runtime_error("missing thumbnail bitmap");
        ReviewBitmap src(e,positive),dst(e,negative);
        if(src.target.width!=dst.target.width||src.target.height!=dst.target.height)
            throw std::runtime_error("thumbnail bitmap dimensions differ");
        sl::negative_thumbnail_rgba(src.target.rgba,src.target.stride,dst.target.rgba,dst.target.stride,
            src.target.width,src.target.height);
    }catch(const std::exception& x){fail(e,x.what());}
}
extern "C" JNIEXPORT jlong JNICALL Java_io_github_englandlobster_lutcamera_Native_saveSonyStream(JNIEnv* e,jclass,jobject stream,jstring path){
    FILE* file=nullptr;std::string output;bool owned=false;
    try{
        jclass cls=e->FindClass("com/sony/scalar/io/MemoryInputStream");if(!cls||!stream||!e->IsInstanceOf(stream,cls))throw std::runtime_error("expected Sony JPEG stream");
        jfieldID field=e->GetFieldID(cls,"mNativeInputStream","I");if(!field)throw std::runtime_error("Sony stream handle missing");
        void* ptr=reinterpret_cast<void*>(static_cast<uintptr_t>(static_cast<uint32_t>(e->GetIntField(stream,field))));if(!ptr)throw std::runtime_error("closed Sony stream");
        static void* lib=dlopen("libStillPlayHAL.so",RTLD_NOW);if(!lib)throw std::runtime_error("StillPlayHAL unavailable");
        auto read=reinterpret_cast<int(*)(void*,uint8_t*,unsigned)>(dlsym(lib,"_ZN6scalar23NativeMemoryInputStream4readEPhj"));if(!read)throw std::runtime_error("Sony stream reader unavailable");
        const char* text=e->GetStringUTFChars(path,nullptr);if(!text)return -1;output=text;e->ReleaseStringUTFChars(path,text);
        int fd=open(output.c_str(),O_WRONLY|O_CREAT|O_EXCL,0600);if(fd<0)throw std::runtime_error("new output unavailable");owned=true;
        file=fdopen(fd,"wb");if(!file){close(fd);throw std::runtime_error("output stream unavailable");}
        std::vector<uint8_t> bytes(256*1024);jlong count=0;
        for(;;){int n=read(ptr,bytes.data(),bytes.size());if(n<0||n>int(bytes.size()))throw std::runtime_error("invalid JPEG stream read");if(!n)break;
            count+=n;if(count>24LL*1024*1024||fwrite(bytes.data(),1,n,file)!=size_t(n))throw std::runtime_error("JPEG write failed");}
        if(fflush(file))throw std::runtime_error("JPEG flush failed");
        if(fsync(fileno(file))&&errno!=EINVAL&&errno!=ENOSYS&&errno!=EOPNOTSUPP)throw std::runtime_error("JPEG sync failed");
        int rc=fclose(file);file=nullptr;if(rc)throw std::runtime_error("JPEG close failed");return count;
    }catch(const std::exception& x){if(file)fclose(file);if(owned)unlink(output.c_str());fail(e,x.what());return -1;}
}
extern "C" JNIEXPORT void JNICALL Java_io_github_englandlobster_lutcamera_Native_deviceValidateUyvy(JNIEnv* e,jclass,jobject image,jint width,jint height){
    try{
        void* m=memory(e,image);unsigned address=0;
        const sl::UyvyLayout layout=uyvyLayout(m,memorySpan(m,address));
        if(layout.width!=unsigned(width)||layout.height!=unsigned(height))
            throw std::runtime_error("developed image and UYVY target dimensions differ");
    }catch(const std::exception& x){fail(e,x.what());}
}
extern "C" JNIEXPORT jstring JNICALL Java_io_github_englandlobster_lutcamera_Native_devicePrescaleInfo(
        JNIEnv* e,jclass,jobject image,jobject input,jint width,jint height){
    try {
        // Same descriptor check as the LUT mapping; its token travels with
        // the output so the LUT can refuse a buffer that changed since.
        const sl::ImageDescriptor d=describe(e,image);
        d.reportedWithinSpan();
        try{d.layout(unsigned(width),unsigned(height));}
        catch(const std::runtime_error&){throw std::runtime_error("pre-scale output and UYVY target dimensions differ");}
        unsigned inputAddress=0;
        const unsigned inputSpan=memorySpan(memory(e,input),inputAddress);
        if(sl::spansOverlap(d.address,d.span,inputAddress,inputSpan))
            throw std::runtime_error("pre-scale output aliases its input memory");
        std::ostringstream info;
        info<<"out_canvas="<<d.canvasWidth<<"x"<<d.canvasHeight<<" out_target="<<d.width<<"x"<<d.height<<"+"<<d.x<<"+"<<d.y
            <<" out_offset="<<d.offset<<" out_mem="<<d.reported<<" desc="<<d.token();
        return e->NewStringUTF(info.str().c_str());
    } catch(const std::exception& x){fail(e,x.what());return nullptr;}
}
extern "C" JNIEXPORT jstring JNICALL Java_io_github_englandlobster_lutcamera_Native_deviceInfo(JNIEnv* e,jclass,jobject image){
    try{void* m=memory(e,image);std::ostringstream json;json<<"{";bool first=true;
        for(const char* key:{"memory-size","image-data-offset","image-canvas-width","image-canvas-height","image-target-width","image-target-height","image-target-x-offset","image-target-y-offset"}){
            const char* value=property(m,key);if(!first)json<<",";first=false;json<<"\""<<key<<"\":";if(value)json<<"\""<<value<<"\"";else json<<"null";
        }json<<"}";return e->NewStringUTF(json.str().c_str());
    }catch(const std::exception& x){fail(e,x.what());return nullptr;}
}
extern "C" JNIEXPORT jbyteArray JNICALL Java_io_github_englandlobster_lutcamera_Native_deviceRead(JNIEnv* e,jclass,jobject image,jint offset,jint length){
    try{void* m=memory(e,image);if(offset<0||length<1||length>1024*1024)throw std::runtime_error("invalid bounded read");
        const char* text=property(m,"memory-size");if(!text)throw std::runtime_error("device memory size unavailable");
        char* end=nullptr;unsigned long size=strtoul(text,&end,0);if(!end||*end||!size||uint64_t(offset)+length>size)throw std::runtime_error("read exceeds device memory");
        std::vector<jbyte> bytes(length);int n=symbol<int(*)(void*,void*,unsigned,unsigned)>("_ZN6scalar18DeviceMemoryDiadem10readBufferEPvjj")(m,bytes.data(),length,offset);
        if(n!=length)throw std::runtime_error("device memory short read");jbyteArray out=e->NewByteArray(n);if(out)e->SetByteArrayRegion(out,0,n,bytes.data());return out;
    }catch(const std::exception& x){fail(e,x.what());return nullptr;}
}
