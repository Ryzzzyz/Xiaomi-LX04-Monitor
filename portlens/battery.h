#pragma once
#include "model.h"
struct Battery {
    wstring name, source;
    int level=-1;
    bool online=false;
    wstring detail;
    wstring value() const {
        return level>=0 && level<=100 ? std::to_wstring(level)+L"%" : L"未上报";
    }
    wstring status() const {
        if(!detail.empty()) return source+L" · "+detail;
        return source+(online?L" · 已连接":level>=0?L" · 上次记录":L" · 未确认连接");
    }
};
inline void decodeScorpio(Battery& b,unsigned char code,unsigned char level){
    b.online=code==0x87 && level>=1 && level<=100;
    b.level=b.online?int(level):-1;
    b.detail=b.online?L"":code==0 && level==0?L"耳机未连接":L"等待读数";
}
struct Wireless {
    vector<Battery> items;
    bool incomplete=false;
};
Wireless batteries(const Scan&);
