#include <windows.h>
#include <setupapi.h>
#include <initguid.h>
#include <devpkey.h>
#include <usbioctl.h>
#include <map>
#include "model.h"
static_assert(sizeof(USB_NODE_CONNECTION_INFORMATION_EX)==35);
static_assert(sizeof(USB_NODE_CONNECTION_INFORMATION_EX_V2)==16);
namespace {
struct Handle {
    HANDLE h;
    explicit Handle(wstring path){
        if(path.find(L"\\\\?\\")!=0 && path.find(L"\\\\.\\")!=0)
            path=L"\\\\.\\"+path;
        h=CreateFileW(path.c_str(),GENERIC_WRITE,FILE_SHARE_READ|FILE_SHARE_WRITE,
                      nullptr,OPEN_EXISTING,0,nullptr);
        if(h==INVALID_HANDLE_VALUE)
            h=CreateFileW(path.c_str(),0,FILE_SHARE_READ|FILE_SHARE_WRITE,
                          nullptr,OPEN_EXISTING,0,nullptr);
    }
    ~Handle(){if(h!=INVALID_HANDLE_VALUE) CloseHandle(h);}
    bool query(DWORD code,void* buf,DWORD len,DWORD minBytes){
        DWORD bytes=0;
        return h!=INVALID_HANDLE_VALUE &&
          DeviceIoControl(h,code,buf,len,buf,len,&bytes,nullptr) && bytes>=minBytes;
    }
    // Root hub names have one ULONG header, port names and keys have two.
    wstring name(DWORD code, ULONG port=0){
        ULONG data[4096]={port};
        int header=port?2:1;
        if(!query(code,data,sizeof(data),header*4+2) || data[header-1]>sizeof(data)) return {};
        data[4095]=0;
        return reinterpret_cast<wchar_t*>(data+header);
    }
};
struct CaseLess {
    bool operator()(const wstring&a,const wstring&b) const {
        return _wcsicmp(a.c_str(),b.c_str())<0;
    }
};
struct Reader {
    std::map<wstring,wstring,CaseLess> names;
    Scan result;
    void readNames(){
        auto set=SetupDiGetClassDevsW(nullptr,L"USB",nullptr,DIGCF_PRESENT|DIGCF_ALLCLASSES);
        if(set==INVALID_HANDLE_VALUE) return;
        SP_DEVINFO_DATA dev{};
        dev.cbSize=sizeof(dev);
        for(DWORD i=0;SetupDiEnumDeviceInfo(set,i,&dev);i++){
            wchar_t key[1024]{},label[1024]{};
            auto property=[&](DWORD id,wchar_t* dest){
                return SetupDiGetDeviceRegistryPropertyW(set,&dev,id,nullptr,
                    reinterpret_cast<BYTE*>(dest),sizeof(key)-2,nullptr) && *dest;
            };
            if(!property(SPDRP_DRIVER,key)) continue;
            DEVPROPTYPE type=0;
            if((SetupDiGetDevicePropertyW(set,&dev,&DEVPKEY_Device_BusReportedDeviceDesc,
                &type,reinterpret_cast<BYTE*>(label),sizeof(label)-2,nullptr,0)
                && type==DEVPROP_TYPE_STRING && label[0]) ||
                property(SPDRP_FRIENDLYNAME,label) || property(SPDRP_DEVICEDESC,label))
            {
                wchar_t friendly[1024]{};
                if(!_wcsicmp(label,L"USB Receiver") && property(SPDRP_FRIENDLYNAME,friendly))
                    names[key]=friendly;
                else names[key]=label;
            }
        }
        SetupDiDestroyDeviceInfoList(set);
    }
    int walk(wstring link,wstring parent,int depth){
        if(link.empty() || depth>6){result.incomplete=true;return -1;}
        Handle hub(link);
        USB_NODE_INFORMATION node{};
        if(!hub.query(IOCTL_USB_GET_NODE_INFORMATION,&node,sizeof(node),sizeof(node))){
            result.incomplete=true;
            return -1;
        }
        int count=0;
        for(ULONG p=1;p<=node.u.HubInformation.HubDescriptor.bNumberOfPorts;p++){
            BYTE buffer[sizeof(USB_NODE_CONNECTION_INFORMATION_EX)+32*sizeof(USB_PIPE_INFO)]{};
            auto info=reinterpret_cast<USB_NODE_CONNECTION_INFORMATION_EX*>(buffer);
            info->ConnectionIndex=p;
            if(!hub.query(IOCTL_USB_GET_NODE_CONNECTION_INFORMATION_EX,buffer,sizeof(buffer),sizeof(*info))){
                result.incomplete=true;
                continue;
            }
            if(info->ConnectionStatus==NoDeviceConnected) continue;
            if(info->ConnectionStatus!=DeviceConnected){result.incomplete=true;continue;}
            USB_NODE_CONNECTION_INFORMATION_EX_V2 v{};
            v.ConnectionIndex=p;
            v.Length=sizeof(v);
            v.SupportedUsbProtocols.Usb300=1;
            bool ok=hub.query(IOCTL_USB_GET_NODE_CONNECTION_INFORMATION_EX_V2,&v,sizeof(v),sizeof(v));
            auto speed=rate(info->Speed,ok,ok && v.Flags.DeviceIsOperatingAtSuperSpeedOrHigher,
                            ok && v.Flags.DeviceIsOperatingAtSuperSpeedPlusOrHigher);
            auto key=hub.name(IOCTL_USB_GET_NODE_CONNECTION_DRIVERKEY_NAME,p);
            wstring label=names.count(key)?names.at(key):L"";
            bool isHub=info->DeviceIsHub;
            if(label.empty()) label=isHub?L"USB 集线器":L"USB 设备";
            wchar_t id[64];
            swprintf(id,64,L"VID %04X   PID %04X",info->DeviceDescriptor.idVendor,info->DeviceDescriptor.idProduct);
            auto path=parent+L"."+std::to_wstring(p);
            auto index=result.devices.size();
            result.devices.push_back({path,label,speed,id,depth,isHub});
            count++;
            if(isHub){
                int children=walk(hub.name(IOCTL_USB_GET_NODE_CONNECTION_NAME,p),path,depth+1);
                result.devices[index].children=children;
            }
        }
        return count;
    }
};
}
Scan enumerate(){
    Reader r;
    r.readNames();
    auto &guid=GUID_DEVINTERFACE_USB_HOST_CONTROLLER;
    auto set=SetupDiGetClassDevsW(&guid,nullptr,nullptr,DIGCF_PRESENT|DIGCF_DEVICEINTERFACE);
    if(set==INVALID_HANDLE_VALUE) return {{},true};
    SP_DEVICE_INTERFACE_DATA iface{};
    iface.cbSize=sizeof(iface);
    DWORD i=0;
    for(;SetupDiEnumDeviceInterfaces(set,nullptr,&guid,i,&iface);++i){
        alignas(SP_DEVICE_INTERFACE_DETAIL_DATA_W) BYTE data[16384]{};
        auto detail=reinterpret_cast<SP_DEVICE_INTERFACE_DETAIL_DATA_W*>(data);
        detail->cbSize=sizeof(*detail);
        if(!SetupDiGetDeviceInterfaceDetailW(set,&iface,detail,sizeof(data),nullptr,nullptr)){
            r.result.incomplete=true;
            continue;
        }
        Handle controller(detail->DevicePath);
        r.walk(controller.name(IOCTL_USB_GET_ROOT_HUB_NAME),L"C"+std::to_wstring(i+1),0);
    }
    if(!i || GetLastError()!=ERROR_NO_MORE_ITEMS) r.result.incomplete=true;
    SetupDiDestroyDeviceInfoList(set);
    return r.result;
}
