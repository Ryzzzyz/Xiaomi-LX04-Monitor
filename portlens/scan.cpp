#include "battery.h"
#include <windows.h>
#include <cstdio>
#include <fcntl.h>
#include <io.h>

// Write JSON on a binary pipe, independent of the Windows console code page.
namespace {
void quoted(const wstring& text) {
    int n = WideCharToMultiByte(CP_UTF8, 0, text.data(), int(text.size()), nullptr, 0, nullptr, nullptr);
    std::string utf8(n, '\0');
    if (n) WideCharToMultiByte(CP_UTF8, 0, text.data(), int(text.size()), utf8.data(), n, nullptr, nullptr);
    putchar('"');
    for (unsigned char c : utf8) {
        if (c < 0x20) printf("\\u%04x", static_cast<unsigned>(c));
        else {
            if (c == '"' || c == '\\') putchar('\\');
            putchar(c);
        }
    }
    putchar('"');
}
const char* boolean(bool value) { return value ? "true" : "false"; }

void emit(const Scan& usb, const Wireless& wireless) {
    printf("{\"devices\":[");
    bool comma = false;
    for (const auto& device : usb.devices) {
        if (comma) putchar(',');
        comma = true;
        printf("{\"path\":"); quoted(device.path);
        printf(",\"name\":"); quoted(device.name);
        printf(",\"speed\":"); quoted(device.speed);
        printf(",\"id\":"); quoted(device.id);
        printf(",\"depth\":%d,\"hub\":%s,\"children\":%d}",
            device.depth, boolean(device.hub), device.children);
    }
    printf("],\"items\":[");
    comma = false;
    for (const auto& item : wireless.items) {
        if (comma) putchar(',');
        comma = true;
        printf("{\"name\":"); quoted(item.name);
        printf(",\"source\":"); quoted(item.source);
        printf(",\"level\":%d,\"online\":%s,\"detail\":", item.level, boolean(item.online));
        quoted(item.detail);
        putchar('}');
    }
    printf("],\"usbPartial\":%s,\"batteryPartial\":%s}\n",
        boolean(usb.incomplete), boolean(wireless.incomplete));
}
}

int main() {
    _setmode(_fileno(stdout), _O_BINARY);
    const auto usb = enumerate();
    const auto wireless = batteries(usb);
    emit(usb, wireless);
    return fflush(stdout) == 0 ? 0 : 1;
}
