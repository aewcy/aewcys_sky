#version 330 core

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uCloudTex;

void main() {
    fragColor = texture(uCloudTex, vUv);
}
