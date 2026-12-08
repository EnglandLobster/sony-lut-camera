#include "uyvy.hpp"
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <iterator>
#include <stdexcept>

namespace {
void dump(const std::string& path,const std::vector<uint8_t>& data) {
    std::ofstream out(path.c_str(),std::ios::binary);
    out.write(reinterpret_cast<const char*>(data.data()),data.size());
    if(!out)throw std::runtime_error("could not write "+path);
}
std::vector<uint8_t> read(const char* path) {
    std::ifstream in(path,std::ios::binary|std::ios::ate);
    auto length=in.tellg();
    if(length<=0)throw std::runtime_error("empty input");
    std::vector<uint8_t> result(static_cast<size_t>(length));
    in.seekg(0);in.read(reinterpret_cast<char*>(result.data()),length);
    if(!in)throw std::runtime_error("could not read input");
    return result;
}
void time(const char* stage,double ms,int trial=0) {
    std::cout<<stage<<'\t'<<trial<<'\t'<<std::fixed<<std::setprecision(3)<<ms<<'\n';
}
}

int main(int argc,char** argv) {
    try {
        if(argc<5)throw std::runtime_error("usage: perf-bench LUT OUT_PREFIX TRIALS rgb|jpeg|preview INPUT|uyvy INPUT WIDTH HEIGHT WORKERS CACHE_MIB");
        const int trials=std::atoi(argv[3]);
        if(trials<1||trials>20)throw std::runtime_error("invalid trial count");
        const std::string mode=argv[4],output=argv[2],digest(64,'a');
        sl::Lut lut;
        for(int trial=0;trial<trials;++trial) {
            double start=sl::milliseconds();
            lut.load(argv[1]);time("cube_load",sl::milliseconds()-start,trial);
        }
        std::remove((output+".LUT").c_str());
        double start=sl::milliseconds();
        lut.saveCompiled(output+".LUT",digest);time("cache_save",sl::milliseconds()-start);
        for(int trial=0;trial<trials;++trial) {
            start=sl::milliseconds();
            lut.loadCompiled(output+".LUT",digest);time("cache_load",sl::milliseconds()-start,trial);
        }

        if(mode=="rgb") {
            const size_t colors=1U<<24;
            std::vector<uint8_t> rgb(3*colors);
            for(int trial=0;trial<trials;++trial) {
                for(size_t i=0;i<colors;++i) {
                    // Odd multiplier permutes the entire RGB cube, including all endpoints.
                    uint32_t color=uint32_t(i)*0x9e3779b1U;
                    rgb[i*3]=color;rgb[i*3+1]=color>>8;rgb[i*3+2]=color>>16;
                }
                start=sl::milliseconds();
                lut.apply(rgb.data(),colors);time("rgb_16m",sl::milliseconds()-start,trial);
            }
            dump(output+".rgb",rgb);
        } else if(mode=="uyvy"&&argc==10) {
            const int width=std::atoi(argv[6]),height=std::atoi(argv[7]),workers=std::atoi(argv[8]),mib=std::atoi(argv[9]);
            if(width<2||width>10000||height<8||height>10000||mib<0||mib>32)throw std::runtime_error("invalid image dimensions or budget");
            auto source=read(argv[5]);
            size_t stride=size_t(width)*2;
            if(source.size()!=stride*height)throw std::runtime_error("inconsistent UYVY file size");
            const int pw=width/8,ph=height/8;
            std::vector<uint8_t> pixels(source.size()),preview(size_t(pw)*ph*4);
            sl::PreviewTarget review={preview.data(),pw,ph,size_t(pw)*4};
            sl::YuvLutTable table(size_t(mib)*1024*1024);
            for(int trial=0;trial<trials;++trial) {
                std::copy(source.begin(),source.end(),pixels.begin());
                start=sl::milliseconds();
                if(mib)table.prepare(lut,pixels.data(),width,height,stride,workers);
                double prepared=sl::milliseconds();
                sl::apply_uyvy(lut,pixels.data(),width,height,stride,workers,true,mib?&table:nullptr,&review);
                double done=sl::milliseconds();
                time("uyvy_prepare",prepared-start,trial);time("uyvy_apply",done-prepared,trial);time("uyvy_total",done-start,trial);
                if(trial==0) {
                    dump(output+".cold.uyvy",pixels);dump(output+".cold.rgba",preview);
                }
            }
            dump(output+".uyvy",pixels);dump(output+".rgba",preview);
        } else if(mode=="jpeg"&&argc==6) {
            sl::Pool pool(1);
            for(int trial=0;trial<trials;++trial) {
                std::remove((output+".jpg").c_str());
                auto stats=sl::process_file(argv[5],output+".jpg",&lut,pool);
                time("jpeg_decode",stats.decode,trial);time("jpeg_lut",stats.lut,trial);
                time("jpeg_encode",stats.encode,trial);time("jpeg_total",stats.total,trial);
            }
        } else if(mode=="preview"&&argc==6) {
            sl::Pool pool(1);
            auto jpeg=read(argv[5]);
            std::vector<uint8_t> rgb;
            for(int trial=0;trial<trials;++trial) {
                int width=0,height=0;
                sl::Stats stats;
                start=sl::milliseconds();
                sl::process_preview(jpeg.data(),jpeg.size(),lut,pool,width,height,stats,rgb);
                time("preview_render",sl::milliseconds()-start,trial);
            }
            dump(output+".rgb",rgb);
        } else {
            throw std::runtime_error("unknown benchmark mode or argument count");
        }
        return 0;
    } catch(const std::exception& error) {
        std::cerr<<error.what()<<'\n';
        return 1;
    }
}
