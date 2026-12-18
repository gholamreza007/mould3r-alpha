#include "MeshImportSettings.h"
namespace MeshImportSettings {
Quality GetQuality() { return Quality::Off; }
void SetQuality(Quality) {}
uint32_t TargetTriangleCount(Quality q) {
    switch (q) {
        case Quality::Off: return 0;
        case Quality::Draft: return 2000;
        case Quality::Normal: return 10000;
        case Quality::High: return 50000;
    }
    return 0;
}
}
