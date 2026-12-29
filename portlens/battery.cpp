#include <windows.h>
#include <setupapi.h>
#include <devpkey.h>
#include <hidsdi.h>
#include <cfgmgr32.h>
#include <algorithm>
#include <map>
#include "battery.h"
namespace {
constexpr DEVPROPKEY power={{0x104ea319,0x6ee2,0x4701,{0xbd,0x47,0x8d,0xdb,0xf4,0x25,0xbb,0xe5}},2};
constexpr DEVPROPKEY connected={{0x83da6326,0x97a6,0x4088,{0x94,0x53,0xa1,0x92,0x3f,0x57,0x3b,0x29}},15};

void bluetooth(Wireless& out){
    auto set=SetupDiGetClassDevsW(nullptr,nullptr,nullptr,DIGCF_PRESENT|DIGCF_ALLCLASSES);
    if(set==INVALID_HANDLE_VALUE){out.incomplete=true;return;}
    std::map<wstring,Battery> groups;
    SP_DEVINFO_DATA dev{};
    dev.cbSize=sizeof(dev);
    for(DWORD i=0;SetupDiEnumDeviceInfo(set,i,&dev);++i){
        wchar_t id[512]{};
        if(!SetupDiGetDeviceInstanceIdW(set,&dev,id,512,nullptr)) continue;
        wstring path=id;
        bool root=path.find(L"BTHENUM\\DEV_")==0 || path.find(L"BTHLE\\DEV_")==0;
        if(!root && path.find(L"BTH")!=0 && path.find(L"HID\\")!=0) continue;
        auto read=[&](const DEVPROPKEY& key,void* dest,DWORD size,DEVPROPTYPE expected){
            DEVPROPTYPE type{};
            return SetupDiGetDevicePropertyW(set,&dev,&key,&type,(BYTE*)dest,size,nullptr,0) && type==expected;
        };
        BYTE level=255;
        bool reported=read(power,&level,1,DEVPROP_TYPE_BYTE) && level<=100;
        if(!root && !reported) continue;
        GUID container{};
        wchar_t group[40]{};
        if(read(DEVPKEY_Device_ContainerId,&container,sizeof(container),DEVPROP_TYPE_GUID))
            StringFromGUID2(container,group,40);
        auto& b=groups[*group?wstring(group):path];
        if(reported) b.level=level;
        if(root){
            wchar_t name[512]{};
            read(DEVPKEY_Device_FriendlyName,name,sizeof(name)-2,DEVPROP_TYPE_STRING);
            b.name=*name?name:L"蓝牙设备";
            b.source=L"蓝牙";
            DEVPROP_BOOLEAN active=0;
            b.online=read(connected,&active,1,DEVPROP_TYPE_BOOLEAN) && active;
        }
    }
    if(GetLastError()!=ERROR_NO_MORE_ITEMS) out.incomplete=true;
    SetupDiDestroyDeviceInfoList(set);
    for(auto& entry:groups){
        auto& b=entry.second;
        if(!b.name.empty() && (b.online || b.level>=0)){
            for(auto& other:groups)
                if(&other.second!=&b && other.second.name==b.name){
                    b.source+=L" "+entry.first.substr(1,4);
                    break;
                }
            out.items.push_back(b);
        }
    }
}

// Only the verified vendor collections are opened. Overlapped operations
// have a deadline, including when the peripheral has gone to sleep.
struct Channel {
    HANDLE h=INVALID_HANDLE_VALUE;
    DWORD length;
    Channel(const wstring& path,USHORT page,USHORT usage,DWORD size):length(size){
        h=CreateFileW(path.c_str(),GENERIC_READ|GENERIC_WRITE,FILE_SHARE_READ|FILE_SHARE_WRITE,
                      nullptr,OPEN_EXISTING,FILE_FLAG_OVERLAPPED,nullptr);
        if(h==INVALID_HANDLE_VALUE) return;
        PHIDP_PREPARSED_DATA data=nullptr;
        HIDP_CAPS caps{};
        if(HidD_GetPreparsedData(h,&data)){
            HidP_GetCaps(data,&caps);
            HidD_FreePreparsedData(data);
        }
        if(caps.UsagePage!=page || caps.Usage!=usage ||
           caps.InputReportByteLength!=size || caps.OutputReportByteLength!=size){
            CloseHandle(h);
            h=INVALID_HANDLE_VALUE;
        }
    }
    ~Channel(){if(h!=INVALID_HANDLE_VALUE) CloseHandle(h);}
    bool transfer(bool send,BYTE* bytes,DWORD timeout){
        if(h==INVALID_HANDLE_VALUE) return false;
        OVERLAPPED ov{};
        DWORD n=0;
        bool ok=send?WriteFile(h,bytes,length,&n,&ov):ReadFile(h,bytes,length,&n,&ov);
        if(!ok){
            if(GetLastError()!=ERROR_IO_PENDING) return false;
            if(!GetOverlappedResultEx(h,&ov,&n,timeout,FALSE)){
                CancelIoEx(h,&ov);
                GetOverlappedResult(h,&ov,&n,TRUE);
                return false;
            }
        }
        return n==length;
    }
    BYTE reply[64]{};
    bool query(std::initializer_list<BYTE> request,int prefix){
        BYTE message[64]{};
        std::copy(request.begin(),request.end(),message);
        if(!transfer(true,message,250)) return false;
        auto end=GetTickCount64()+400;
        for(int i=0;i<8;i++){
            auto now=GetTickCount64();
            if(now>=end || !transfer(false,reply,DWORD(end-now))) return false;
            if(!memcmp(message,reply,prefix)) return true;
            if(reply[1]==0xff && reply[2]==0xaa) break;
        }
        return false;
    }
};

// Misiom O HUB audio control protocol. See battery-hub/battery-hub issue 451.
// The driver writes the output buffer even when bytesReturned is zero.
void scorpio(Wireless& out,bool dongle){
    GUID audio={0x6994ad04,0x93ef,0x11d0,{0xa3,0xcc,0x00,0xa0,0xc9,0x22,0x31,0x96}};
    ULONG size=0;
    if(CM_Get_Device_Interface_List_SizeW(&size,&audio,nullptr,0)!=CR_SUCCESS || !size){
        out.incomplete=true;
        return;
    }
    vector<wchar_t> list(size+1);
    if(CM_Get_Device_Interface_ListW(&audio,nullptr,list.data(),size,0)!=CR_SUCCESS){
        out.incomplete=true;
        return;
    }
    Battery b{L"Misiom Scorpio 天蝎座",L"2.4 GHz"};
    b.detail=L"需觅声音频驱动";
    for(auto p=list.data();*p;p+=wcslen(p)+1){
        wstring path=p;
        CharLowerBuffW(path.data(),DWORD(path.size()));
        if(path.find(L"#vid_3206&pid_7015&mi_00#")==wstring::npos) continue;
        dongle=true;
        if(path.compare(path.size()-8,8,L"\\xmosctl")!=0) continue;
        b.detail=L"驱动暂不可用";
        HANDLE h=CreateFileW(p,GENERIC_READ|GENERIC_WRITE,FILE_SHARE_READ|FILE_SHARE_WRITE,
                             nullptr,OPEN_EXISTING,FILE_FLAG_OVERLAPPED,nullptr);
        if(h!=INVALID_HANDLE_VALUE){
            DWORD request[32]={23,67,23,0x87,0,0,1};
            BYTE reply[128]={0xff,0xff};
            DWORD bytes=0;
            OVERLAPPED ov{};
            BOOL ok=DeviceIoControl(h,0x2214d3,request,sizeof(request),reply,sizeof(reply),&bytes,&ov);
            if(!ok && GetLastError()==ERROR_IO_PENDING){
                ok=GetOverlappedResultEx(h,&ov,&bytes,750,FALSE);
                if(!ok){
                    CancelIoEx(h,&ov);
                    GetOverlappedResult(h,&ov,&bytes,TRUE);
                }
            }
            if(ok) decodeScorpio(b,reply[0],reply[1]);
            CloseHandle(h);
        }
        out.items.push_back(b);
        return;
    }
    if(dongle) out.items.push_back(b);
}

void receivers(Wireless& out,const Scan& scan){
    bool headset=false;
    GUID guid;
    HidD_GetHidGuid(&guid);
    auto set=SetupDiGetClassDevsW(&guid,nullptr,nullptr,DIGCF_PRESENT|DIGCF_DEVICEINTERFACE);
    if(set==INVALID_HANDLE_VALUE){out.incomplete=true;return;}
    SP_DEVICE_INTERFACE_DATA iface{};
    iface.cbSize=sizeof(iface);
    std::map<wstring,wstring> controls,keys;
    for(DWORD i=0;SetupDiEnumDeviceInterfaces(set,nullptr,&guid,i,&iface);++i){
        alignas(SP_DEVICE_INTERFACE_DETAIL_DATA_W) BYTE data[4096]{};
        auto d=reinterpret_cast<SP_DEVICE_INTERFACE_DETAIL_DATA_W*>(data);
        d->cbSize=sizeof(*d);
        SP_DEVINFO_DATA dev{};
        dev.cbSize=sizeof(dev);
        if(!SetupDiGetDeviceInterfaceDetailW(set,&iface,d,sizeof(data),nullptr,&dev)) continue;
        wstring path=d->DevicePath;
        CharLowerBuffW(path.data(),DWORD(path.size()));
        if(path.find(L"#vid_3206&pid_7015&mi_03&col02#")!=wstring::npos) headset=true;
        if(path.find(L"#vid_046d&pid_c547&mi_02&col02#")!=wstring::npos){
            Battery b{L"Logitech LIGHTSPEED",L"2.4 GHz"};
            for(auto& u:scan.devices)
                if(u.id==L"VID 046D   PID C547" && u.name!=L"USB Receiver") b.name=u.name;
            Channel mouse(path,0xff00,2,20);
            wchar_t product[128]{};
            if(HidD_GetProductString(mouse.h,product,sizeof(product)-2) && *product && _wcsicmp(product,L"USB Receiver"))
                b.name=product;
            for(int attempt=0;attempt<2;++attempt){
                if(!mouse.query({17,1,0,11,0x10,4},4)) continue;
                BYTE feature=mouse.reply[4];
                if(feature && mouse.query({17,1,feature,0x1b},4) && mouse.reply[4]<=100){
                    b.level=mouse.reply[4];
                    b.online=true;
                    break;
                }
            }
            out.items.push_back(b);
        }
        if(path.find(L"#vid_0b05&pid_1ace&mi_02&col0")==wstring::npos) continue;
        GUID container{};
        DEVPROPTYPE type{};
        wchar_t group[40]{};
        if(!SetupDiGetDevicePropertyW(set,&dev,&DEVPKEY_Device_ContainerId,&type,
            (BYTE*)&container,sizeof(container),nullptr,0) || type!=DEVPROP_TYPE_GUID) continue;
        StringFromGUID2(container,group,40);
        if(path.find(L"&col01#")!=wstring::npos) controls[group]=path;
        if(path.find(L"&col02#")!=wstring::npos) keys[group]=path;
    }
    SetupDiDestroyDeviceInfoList(set);
    scorpio(out,headset);
    for(auto& [id,path]:keys){
        if(!controls.count(id)) continue;
        Channel control(controls[id],0xff02,1,64);
        if(!control.query({1,0xa0},2) || control.reply[5]!=0x85 || control.reply[6]!=0x1a) continue;
        Battery b{L"ROG Azoth 夜魔",L"2.4 GHz"};
        Channel keyboard(path,0xff00,1,64);
        if(keyboard.query({2,0x12,1},3) && keyboard.reply[6]>0 && keyboard.reply[6]<=100){
            b.online=true;
            b.level=keyboard.reply[6];
        }
        out.items.push_back(b);
    }
}
}
Wireless batteries(const Scan& scan){
    Wireless out;
    bluetooth(out);
    receivers(out,scan);
    std::stable_sort(out.items.begin(),out.items.end(),[](auto& a,auto& b){
        return a.online>b.online;
    });
    return out;
}
