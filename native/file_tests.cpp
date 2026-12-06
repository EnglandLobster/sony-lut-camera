#include "core.hpp"
#include <cstdio>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
void check(bool value,const char* message) {
    if(!value)throw std::runtime_error(message);
}
}

int main(int argc,char** argv){
    try{
        check(argc==6,"file-tests input.jpg lut.cube lut.bin digest output-directory");
        sl::Lut parsed,lut;parsed.load(argv[2]);parsed.saveCompiled(argv[3],argv[4]);lut.loadCompiled(argv[3],argv[4]);
        sl::Pool pool(1);
        std::vector<uint8_t> original(750*498*4),graded(original.size());
        for(int strength:{0,50,100}){
            sl::FileOptions options;
            options.quality=95;options.strength=strength;options.cameraMetadata=true;options.requireSync=true;
            for(sl::FileReview* review:{&options.originalReview,&options.gradedReview}){
                review->width=750;review->height=498;review->stride=750*4;
            }
            options.originalReview.pixels=original.data();options.gradedReview.pixels=graded.data();
            const std::string output=std::string(argv[5])+"/grade"+std::to_string(strength)+".jpg";
            sl::Stats stats=sl::process_file(argv[1],output,&lut,pool,options);
            check(stats.width==4912&&stats.height==3264&&stats.rowBytes==4912*3*64&&!stats.syncError,"full-resolution row budget");
            for(size_t i=0;i<graded.size();i+=4){
                uint8_t pixel[]={original[i],original[i+1],original[i+2]};
                lut.apply(pixel,1,100);
                for(int c=0;c<3;++c)
                    check(graded[i+c]==(original[i+c]*(100-strength)+pixel[c]*strength+50)/100,"review strength");
                check(original[i+3]==255&&graded[i+3]==255,"all review rows filled");
            }
            puts(stats.json().c_str());
        }
        bool failed=false;
        try{
            sl::FileOptions options;options.strength=101;
            sl::process_file(argv[1],std::string(argv[5])+"/bad.jpg",&lut,pool,options);
        }catch(const std::exception&){failed=true;}
        check(failed,"reject invalid strength");
        return 0;
    }catch(const std::exception& error){fprintf(stderr,"FAIL %s\n",error.what());return 1;}
}
