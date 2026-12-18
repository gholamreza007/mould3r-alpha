#pragma once
#include <cstdint>
namespace MeshImportSettings {
enum class Quality : int { Off = 0, Draft = 1, Normal = 2, High = 3 };
Quality GetQuality();
void SetQuality(Quality q);
uint32_t TargetTriangleCount(Quality q);
}
