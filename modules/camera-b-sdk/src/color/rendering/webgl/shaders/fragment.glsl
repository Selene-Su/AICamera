#version 300 es
precision highp float;
precision highp sampler3D;
uniform sampler2D uImage;
uniform sampler3D uLut;
uniform vec4 uCrop;
uniform float uLutSize;
uniform vec3 uPalette;
uniform vec3 uLuma;
uniform vec2 uLimits;
uniform vec2 uRails;
uniform bool uProtectOutput;
in vec2 vUV;
out vec4 outColor;

vec3 applyManualColor(vec3 color) {
  float y = dot(color, uLuma);
  float target = y * (1.0 + uPalette.y) / (1.0 + y * uPalette.y);
  float low = min(color.r, min(color.g, color.b));
  float high = max(color.r, max(color.g, color.b));
  float scale = min(1.0, uPalette.x) + max(0.0, uPalette.x - 1.0) * (1.0 - uLimits.x * (high - low));
  float knee = uLimits.y * min(1.0, abs(scale - 1.0) + abs(uPalette.y));
  float demand = max((high - y) * scale / max(1e-8, 1.0 - target), (y - low) * scale / max(1e-8, target));
  float start = 1.0 - knee;
  if (demand > start) {
    float excess = demand - start;
    scale *= (start + knee * excess / (knee + excess)) / demand;
  }
  return vec3(target) + (color - y) * scale;
}

float protectOutputChannel(float source, float target) {
  bool upper = target > source;
  float before = upper ? 1.0 - source : source;
  float after = upper ? 1.0 - target : target;
  float floorValue = min(before, uRails.x);
  float penetration = floorValue + uRails.y - after;
  if (penetration <= 0.0) return target;
  float guarded = min(before, floorValue + uRails.y * uRails.y / (uRails.y + penetration));
  return upper ? 1.0 - guarded : guarded;
}

void main() {
  vec4 original = texture(uImage, uCrop.xy + vUV * uCrop.zw);
  vec3 address = (original.rgb * (uLutSize - 1.0) + 0.5) / uLutSize;
  vec3 adjusted = applyManualColor(texture(uLut, address).rgb);
  vec3 guarded = uProtectOutput ? vec3(protectOutputChannel(original.r, adjusted.r),
                      protectOutputChannel(original.g, adjusted.g),
                      protectOutputChannel(original.b, adjusted.b)) : adjusted;
  outColor = vec4(mix(original.rgb, guarded, uPalette.z), original.a);
}
