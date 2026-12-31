#version 300 es
precision highp float;
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNor;
layout(location = 2) in float aMat;
uniform mat4 uModel, uViewProj;
uniform vec4 uCrop;
uniform vec2 uMirror;            // on/off, height of the record
uniform vec3 uEye, uMetal;
out vec3 vV;                     // towards the eye
out mediump vec3 vN;
out vec3 vUvH;                   // place on the plate, height over the record
flat out mediump vec4 vF;        // reflected colour, roughness level
flat out mediump vec3 vA;        // own colour
void main() {
    vec4 w = uModel * vec4(aPos, 1.0);
    vV = uEye - w.xyz;
    vN = mat3(uModel) * aNor;
    vUvH.z = w.z - uMirror.y;
    if (uMirror.x > 0.5) w.z = 2.0 * uMirror.y - w.z;
    vec4 c = uViewProj * w;
    vUvH.xy = vec2(c.x / c.w * 0.5 + 0.5, 0.5 - c.y / c.w * 0.5);
    vec2 s = (vUvH.xy - uCrop.zw) / uCrop.xy;        // from the plate to the screen
    c.xy = vec2(s.x * 2.0 - 1.0, 1.0 - s.y * 2.0) * c.w;
    gl_Position = c;
    int m = int(aMat + 0.5);
    if (m == 0) { vA = vec3(0.0); vF = vec4(vec3(0.83, 0.58, 0.27) * uMetal, 0.25); }
    else if (m == 1) { vA = vec3(0.030); vF = vec4(vec3(0.045), 0.95); }
    else if (m == 2) { vA = vec3(0.70, 0.62, 0.47); vF = vec4(vec3(0.04), 0.95); }
    else { vA = vec3(0.0); vF = vec4(vec3(0.62), 0.4); }
}
