#pragma once
#include <string>
#include <vector>
#include <set>
using std::wstring;
using std::vector;
struct Device {
    wstring path, name, speed, id;
    int depth;
    bool hub;
    int children=0;
};
struct Scan {
    vector<Device> devices;
    bool incomplete=false;
    int hubs() const {
        int n=0;
        for(auto &d:devices) n+=d.hub;
        return n;
    }
    vector<int> visible(const std::set<wstring>& folded) const {
        vector<int> out;
        int hide=-1;
        for(int i=0;i<int(devices.size());i++){
            auto &d=devices[i];
            if(hide>=0 && d.depth>hide) continue;
            hide=d.hub && folded.count(d.path)?d.depth:-1;
            out.push_back(i);
        }
        return out;
    }
};
inline wstring rate(int speed,bool v2,bool super,bool plus){
    if(plus) return L"≥10 Gb/s";
    if(super || speed==3) return v2?L"5 Gb/s":L"≥5 Gb/s";
    switch(speed){
        case 0:return L"1.5 Mb/s";
        case 1:return L"12 Mb/s";
        case 2:return L"480 Mb/s";
        default:return L"未知";
    }
}
Scan enumerate();
