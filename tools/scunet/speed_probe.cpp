// SPDX-License-Identifier: GPL-3.0-or-later
// SCUNet tile timing on the phone under different CPU settings: usage dn2 param bin
#include "net.h"
#include "cpu.h"
#include <chrono>
#include <cstdio>
#include <cstdlib>
int main(int argc,char**argv){
  struct V{const char*name;int powersave;int threads;int fp16s;int fp16a;};
  V vs[]={{"app now (all, t4, fp16 storage)",0,4,1,0},{"big t4 fp16 storage",2,4,1,0},{"big t4 fp32",2,4,0,0},{"big t4 fp16 arith",2,4,1,1},{"all t8 fp16 storage",0,8,1,0},{"big t1 fp16 storage",2,1,1,0}};
  ncnn::Mat in(256,256,3); for(int i=0;i<256*256*3;i++) ((float*)in.data)[i]=(rand()%1000)/1000.f;
  for(auto&v:vs){
    ncnn::set_cpu_powersave(v.powersave);
    ncnn::Net net; net.opt.use_vulkan_compute=false; net.opt.num_threads=v.threads;
    net.opt.use_fp16_packed=v.fp16s; net.opt.use_fp16_storage=v.fp16s; net.opt.use_fp16_arithmetic=v.fp16a;
    if(net.load_param(argv[1])||net.load_model(argv[2])) return 1;
    double ts[2];
    for(int r=0;r<2;r++){ auto t0=std::chrono::steady_clock::now(); ncnn::Extractor ex=net.create_extractor(); ex.input("in0",in); ncnn::Mat out; ex.extract("out0",out);
      ts[r]=std::chrono::duration<double>(std::chrono::steady_clock::now()-t0).count(); }
    printf("%-34s first %.1fs, second %.1fs\n",v.name,ts[0],ts[1]); fflush(stdout);
  }
}
