// SPDX-License-Identifier: GPL-3.0-or-later
// Sky model on the phone under different CPU settings: usage probe4 param bin in.rgba
#include "net.h"
#include "cpu.h"
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iterator>
#include <vector>
static std::vector<uint8_t> runOnce(ncnn::Net& net, const std::vector<uint8_t>& rgba) {
  ncnn::Mat in=ncnn::Mat::from_pixels_resize(rgba.data(),ncnn::Mat::PIXEL_RGBA2RGB,384,384,384*4,384,384);
  const float mean[3]={0.485f,0.456f,0.406f}, sd[3]={0.229f,0.224f,0.225f};
  for(int c=0;c<3;c++){float*p=in.channel(c);float a=1/(255.f*sd[c]),b=-mean[c]/sd[c];for(int i=0;i<384*384;i++)p[i]=p[i]*a+b;}
  ncnn::Extractor ex=net.create_extractor(); ex.input("in0",in); ncnn::Mat out; ex.extract("out0",out);
  std::vector<uint8_t> m(384*384); const float*p=out.channel(0);
  for(int i=0;i<384*384;i++) m[i]=(uint8_t)lround(std::min(std::max(p[i],0.f),1.f)*255);
  return m;
}
int main(int argc,char**argv){
  std::ifstream input(argv[3], std::ios::binary);
  std::vector<uint8_t> rgba((std::istreambuf_iterator<char>(input)), {});
  std::vector<uint8_t> ref;
  { ncnn::Net net; net.opt.num_threads=1; net.opt.use_fp16_storage=false; net.opt.use_fp16_packed=false; net.opt.use_fp16_arithmetic=false; net.opt.use_bf16_storage=false;
    net.load_param(argv[1]); net.load_model(argv[2]); ref=runOnce(net,rgba); }
  printf("cpus %d big %d little %d\n", ncnn::get_cpu_count(), ncnn::get_big_cpu_count(), ncnn::get_little_cpu_count());
  struct V{const char*name;int powersave;int threads;int a55;int winograd;int sgemm;int packing;};
  V vs[]={{"all-cores t4",0,4,-1,1,1,1},{"big-cores t4",2,4,-1,1,1,1},{"little-cores t4",1,4,-1,1,1,1},
          {"all t4 a55=0",0,4,0,1,1,1},{"all t4 a55=1",0,4,1,1,1,1},{"big t4 a55=1",2,4,1,1,1,1},
          {"all t4 nowinograd",0,4,-1,0,1,1},{"all t4 nosgemm",0,4,-1,1,0,1},{"all t4 nopacking",0,4,-1,1,1,0},
          {"big t2",2,2,-1,1,1,1},{"little t2",1,2,-1,1,1,1}};
  for(auto&v:vs){
    ncnn::set_cpu_powersave(v.powersave);
    ncnn::Net net; net.opt.use_vulkan_compute=false; net.opt.use_fp16_packed=false; net.opt.use_fp16_storage=false; net.opt.use_fp16_arithmetic=false; net.opt.use_bf16_storage=false;
    net.opt.num_threads=v.threads; if(v.a55>=0) net.opt.use_a53_a55_optimized_kernel=v.a55;
    net.opt.use_winograd_convolution=v.winograd; net.opt.use_sgemm_convolution=v.sgemm; net.opt.use_packing_layout=v.packing;
    if(net.load_param(argv[1])||net.load_model(argv[2])) return 1;
    int bad=0; double t=0;
    for(int r=0;r<4;r++){
      auto t0=std::chrono::steady_clock::now();
      auto m=runOnce(net,rgba);
      t+=std::chrono::duration<double>(std::chrono::steady_clock::now()-t0).count();
      long d=0; for(size_t i=0;i<m.size();i++) if(abs(m[i]-ref[i])>20) d++;
      if(d) bad++;
    }
    printf("%-20s a55=%d -> %d/4 wrong, %.2fs per run\n",v.name,(int)net.opt.use_a53_a55_optimized_kernel,bad,t/4); fflush(stdout);
  }
  ncnn::set_cpu_powersave(0);
}
