// Header lines written by DaVinci Resolve and other grading software: what
// the parser accepts, what it must refuse, and that LUT_3D_INPUT_RANGE is
// exactly DOMAIN_MIN / DOMAIN_MAX. Capture, reference photos, the viewfinder
// fit and ＋RAW's Lightroom table all read the compiled table, so equal
// compiled bytes mean equal colours everywhere.
#include "core.hpp"
#include "preview_fit.hpp"
#include <cstdio>
#include <fstream>
#include <iterator>
#include <stdexcept>
#include <string>

static std::string dir;
static void check(bool yes,const std::string& why){if(!yes)throw std::runtime_error(why);}
static std::string rows() {
    std::string s;
    char line[96];
    for(int b=0;b<3;++b)for(int g=0;g<3;++g)for(int r=0;r<3;++r) {
        std::snprintf(line,sizeof(line),"%.6f %.6f %.6f\n",r*r/4.0,g*.45+b*.02,b*.4+r*.05);
        s+=line;
    }
    return s;
}
static std::string file(const std::string& text) {
    const std::string path=dir+"/PARSE.CUB";
    std::ofstream f(path.c_str(),std::ios::binary);f<<text;f.close();
    check(bool(f),"cannot write fixture");
    return path;
}
static std::string compiled(const std::string& text) {
    sl::Lut lut;lut.load(file(text));
    const std::string path=dir+"/PARSE.BIN";
    lut.saveCompiled(path,std::string(64,'a'));
    std::ifstream f(path.c_str(),std::ios::binary);
    return std::string((std::istreambuf_iterator<char>(f)),std::istreambuf_iterator<char>());
}
static void same(const std::string& a,const std::string& b,const char* why) {
    check(compiled(a)==compiled(b),why);
    sl::Lut x,y;x.load(file(a));y.load(file(b));
    const auto fx=sl::fit_preview(x),fy=sl::fit_preview(y);
    check(fx.matrix==fy.matrix&&fx.gamma==fy.gamma,std::string(why)+" (viewfinder fit)");
}
static void rejected(const std::string& text,const char* expected) {
    sl::Lut lut;
    try{lut.load(file(text));}
    catch(const std::exception& e) {
        check(std::string(e.what()).find(expected)!=std::string::npos,std::string("wrong reason: ")+e.what()+" for\n"+text.substr(0,120));
        return;
    }
    check(false,"accepted:\n"+text.substr(0,120));
}
int main(int argc,char** argv){try{
    check(argc==2,"usage: cube-parse-tests output-directory");dir=argv[1];
    const std::string size="LUT_3D_SIZE 3\n",data=rows(),plain=size+data;
    const std::string wide="DOMAIN_MIN -0.25 -0.25 -0.25\nDOMAIN_MAX 1.5 1.5 1.5\n",wideRange="LUT_3D_INPUT_RANGE -0.25 1.5\n";

    same("TITLE \"x\"\n"+size+"LUT_3D_INPUT_RANGE 0.0 1.0\n"+data,plain,"0-1 range equals no range");
    same("LUT_3D_INPUT_RANGE 0 1\n"+plain,plain,"range before the size");
    same(size+wideRange+data,size+wide+data,"other range equals DOMAIN, after the size");
    same(wideRange+size+data,size+wide+data,"other range equals DOMAIN, before the size");
    same(size+"LUT_3D_INPUT_RANGE\t-0.25  1.5 # note\r\n"+data,size+wide+data,"tabs, comment, CRLF");
    check(compiled(size+wideRange+data)!=compiled(plain),"a different range changes the table");

    same(size+wide+wideRange+data,size+wide+data,"matching DOMAIN first");
    same(size+wideRange+wide+data,size+wide+data,"matching DOMAIN second");
    same(size+wideRange+"DOMAIN_MAX 1.5 1.5 1.5\n"+data,size+wide+data,"one matching DOMAIN line");
    rejected(size+"DOMAIN_MIN 0 0 0\nDOMAIN_MAX 1 1 1\n"+wideRange+data,"domain conflicts");
    rejected(size+wideRange+"DOMAIN_MAX 1.5 1.5 1.4\n"+data,"domain conflicts");

    const char* invalid[]={"","0","0 1 2","a b","0 1x","nan 1","0 inf","1 0","0.5 0.5"};
    for(const char* value:invalid) {
        rejected(size+"LUT_3D_INPUT_RANGE "+value+"\n"+data,"domain");
        rejected(std::string("LUT_3D_INPUT_RANGE ")+value+"\n"+size+data,"domain");
    }
    rejected(size+"LUT_3D_INPUT_RANGE 0 1\nLUT_3D_INPUT_RANGE 0 1\n"+data,"domain");

    // These change what the numbers mean: refused with their own reason.
    rejected("LUT_IN_VIDEO_RANGE\n"+plain,"video range");
    rejected(size+"LUT_OUT_VIDEO_RANGE\n"+data,"video range");
    rejected("LUT_1D_INPUT_RANGE 0 1\nLUT_1D_SIZE 2\n0 0 0\n1 1 1\n","1D / combined");
    rejected("LUT_1D_SIZE 2\nLUT_1D_INPUT_RANGE 0 1\n"+size+"0 0 0\n1 1 1\n"+data,"1D / combined");
    rejected("SOME_KEYWORD 1\n"+plain,"cube data row");
    std::remove((dir+"/PARSE.CUB").c_str());std::remove((dir+"/PARSE.BIN").c_str());
    std::puts("PASS cube headers: LUT_3D_INPUT_RANGE = DOMAIN (compiled bytes, viewfinder fit), either order, with DOMAIN, invalid ranges, video range, 1D and unknown keywords refused");
    return 0;
}catch(const std::exception& e){std::fprintf(stderr,"FAIL %s\n",e.what());return 1;}}
