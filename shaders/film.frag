#version 300 es
// The film response as a small cube of colours, drawn once per slice: the stick reads it instead of computing it for every pixel.
precision highp float;
uniform vec3 uLook;                                // slice, contrast, saturation
out vec4 o;
void main() {
    // evenly spaced in stops, from black to 4 stops over white
    vec3 c = exp2(vec3(gl_FragCoord.xy - 0.5, uLook.x) / 31.0 * 16.5 - 12.47393);
    // film-like curve (AgX fit): bright flames turn pale instead of clipping to orange
    c = mat3(0.842479, 0.042328, 0.042376, 0.078434, 0.878469, 0.078434, 0.079224, 0.079166, 0.879143) * c;
    c = clamp((log2(max(c, 1e-10)) + 12.47393) / 16.5, 0.0, 1.0);
    vec3 a = c * c, b = a * a;
    c = 15.5 * b * a - 40.14 * b * c + 31.96 * b - 6.868 * a * c + 0.4298 * a + 0.1191 * c - 0.00232;
    float l = dot(c, vec3(0.2126, 0.7152, 0.0722));
    c = pow(max(c, 0.0), vec3(uLook.y));
    c = l + (c - l) * uLook.z;
    c = mat3(1.196879, -0.052897, -0.052972, -0.098021, 1.151903, -0.098043, -0.099030, -0.098961, 1.151074) * c;
    o = vec4(clamp(c, 0.0, 1.0), 1.0);
}
