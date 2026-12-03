import type { FilterConfig } from '../../../shared/types/filter.types';
import { activeLookId } from '../../library/catalog/filterCatalog';
import { LUMA, MANUAL_GRADING, mapPalette } from '../../grading/colorMapping';
import { OUTPUT_RAILS } from '../../grading/colorMath';
import { sourceSize, type PixelCrop, type RenderSource } from '../CropRenderer';
import { getLut } from '../lut/LutManager';
import type { ColorLut } from '../lut/LutTypes';
import { createProgram } from './ShaderProgram';

export class WebGLRenderer {
  readonly canvas = document.createElement('canvas');
  private gl: WebGL2RenderingContext;
  private program: WebGLProgram;
  private imageTexture: WebGLTexture;
  private lutTexture: WebGLTexture;
  private cropLoc: WebGLUniformLocation | null;
  private sizeLoc: WebGLUniformLocation | null;
  private paletteLoc: WebGLUniformLocation | null;
  private lastSource: RenderSource | null = null;
  private lastLut: ColorLut | null = null;
  private protectLoc: WebGLUniformLocation | null;
  private maxTextureSize: number;
  private viewportLimits: Int32Array;

  constructor() {
    const gl = this.canvas.getContext('webgl2', {
      alpha: true, premultipliedAlpha: false, depth: false, stencil: false, antialias: false,
      preserveDrawingBuffer: false,
    });
    if (!gl) throw new Error('当前浏览器未提供 WebGL2');
    this.gl = gl;
    try {
      this.program = createProgram(gl);
      const sourceTexture = gl.createTexture(), lutTexture = gl.createTexture();
      if (!sourceTexture || !lutTexture) throw new Error('GPU 无法分配纹理');
      this.imageTexture = sourceTexture; this.lutTexture = lutTexture;
      this.maxTextureSize = gl.getParameter(gl.MAX_TEXTURE_SIZE);
      this.viewportLimits = gl.getParameter(gl.MAX_VIEWPORT_DIMS);
      gl.disable(gl.DITHER);
      gl.useProgram(this.program);
      this.cropLoc = gl.getUniformLocation(this.program, 'uCrop');
      this.sizeLoc = gl.getUniformLocation(this.program, 'uLutSize');
      this.paletteLoc = gl.getUniformLocation(this.program, 'uPalette');
      this.protectLoc = gl.getUniformLocation(this.program, 'uProtectOutput');
      gl.uniform1i(gl.getUniformLocation(this.program, 'uImage'), 0);
      gl.uniform1i(gl.getUniformLocation(this.program, 'uLut'), 1);
      gl.uniform3f(gl.getUniformLocation(this.program, 'uLuma'), ...LUMA);
      gl.uniform2f(gl.getUniformLocation(this.program, 'uLimits'), MANUAL_GRADING.vividRestraint, MANUAL_GRADING.gamutKnee);
      gl.uniform2f(gl.getUniformLocation(this.program, 'uRails'), OUTPUT_RAILS.floor, OUTPUT_RAILS.shoulder);
      gl.pixelStorei(gl.UNPACK_ALIGNMENT, 1);
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
      gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
      for (const [unit, target, texture] of [
        [gl.TEXTURE0, gl.TEXTURE_2D, this.imageTexture],
        [gl.TEXTURE1, gl.TEXTURE_3D, this.lutTexture],
      ] as const) {
        gl.activeTexture(unit);
        gl.bindTexture(target, texture);
        gl.texParameteri(target, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
        gl.texParameteri(target, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
        gl.texParameteri(target, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
        gl.texParameteri(target, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
        if (target === gl.TEXTURE_3D) gl.texParameteri(target, gl.TEXTURE_WRAP_R, gl.CLAMP_TO_EDGE);
      }
    } catch (error) {
      gl.getExtension('WEBGL_lose_context')?.loseContext();
      throw error;
    }
  }

  draw(source: RenderSource, crop: PixelCrop, width: number, height: number, config: FilterConfig,
    lut: ColorLut = getLut(activeLookId(config))) {
    const gl = this.gl, size = sourceSize(source);
    if (gl.isContextLost()) throw new Error('WebGL2 上下文已丢失');
    if (Math.max(size.width, size.height) > this.maxTextureSize ||
      width > this.viewportLimits[0] || height > this.viewportLimits[1]) throw new Error('图片超出 GPU 纹理或视口上限');
    if (this.canvas.width !== width) this.canvas.width = width;
    if (this.canvas.height !== height) this.canvas.height = height;
    if (gl.drawingBufferWidth !== width || gl.drawingBufferHeight !== height) throw new Error('GPU 输出尺寸不足');
    // A camera can paint a new frame into the same canvas between calls.
    if (source !== this.lastSource || 'getContext' in source) {
      gl.activeTexture(gl.TEXTURE0);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, source);
      if (gl.getError() !== gl.NO_ERROR) throw new Error('原图纹理上传失败');
      this.lastSource = 'getContext' in source ? null : source;
    }
    if (lut !== this.lastLut) {
      gl.activeTexture(gl.TEXTURE1);
      gl.texImage3D(gl.TEXTURE_3D, 0, gl.RGB8, lut.size, lut.size, lut.size, 0, gl.RGB, gl.UNSIGNED_BYTE, lut.data);
      if (gl.getError() !== gl.NO_ERROR) throw new Error('3D LUT 纹理上传失败');
      gl.uniform1f(this.sizeLoc, lut.size);
      gl.uniform1i(this.protectLoc, lut.lookId ? 0 : 1);
      this.lastLut = lut;
    }
    const palette = mapPalette(config);
    gl.viewport(0, 0, width, height);
    gl.uniform4f(this.cropLoc, crop.x / size.width, crop.y / size.height, crop.width / size.width, crop.height / size.height);
    gl.uniform3f(this.paletteLoc, palette.saturation, palette.tone, palette.intensity);
    gl.drawArrays(gl.TRIANGLES, 0, 3);
    if (gl.getError() !== gl.NO_ERROR || gl.isContextLost()) throw new Error('GPU 图像绘制失败');
    return this.canvas;
  }

  dispose() {
    this.gl.deleteTexture(this.imageTexture);
    this.gl.deleteTexture(this.lutTexture);
    this.gl.deleteProgram(this.program);
    this.lastSource = null;
    this.gl.getExtension('WEBGL_lose_context')?.loseContext();
    this.canvas.width = this.canvas.height = 1;
  }
}
