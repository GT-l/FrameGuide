"""Run the production shaders against a 1px external texture on headless Mesa.

Run from the repository root with python3 scripts/check-lut-gl.py.
Requires libEGL.so.1, Mesa llvmpipe, EGL_KHR_gl_texture_2D_image and
GL_OES_EGL_image_external_essl3. Does not exercise Android SurfaceTexture.
"""
import ctypes as c
import os
import re
from pathlib import Path
os.environ.update(MESA_SHADER_CACHE_DISABLE="true",EGL_PLATFORM="surfaceless",LIBGL_ALWAYS_SOFTWARE="1")
egl=c.CDLL("libEGL.so.1")
P,I,F,S=c.c_void_p,c.c_int,c.c_float,c.c_char_p
egl.eglGetProcAddress.argtypes=[S]
egl.eglGetProcAddress.restype=P


def fn(name,result,*args):
    addr=egl.eglGetProcAddress(name.encode())
    if not addr:
        raise RuntimeError(name)
    return c.CFUNCTYPE(result,*args)(addr)


def ints(*args):
    return (I*len(args))(*args)


# EGL pbuffer with ES3 and RGBA8.
d=fn("eglGetDisplay",P,P)(None)
assert fn("eglInitialize",I,P,P,P)(d,None,None)
conf=P()
count=I()
attr=ints(0x3033,1,0x3040,64,0x3024,8,0x3023,8,0x3022,8,0x3021,8,0x3038)
assert fn("eglChooseConfig",I,P,P,P,I,P)(d,attr,c.byref(conf),1,c.byref(count)) and count.value
ctx=fn("eglCreateContext",P,P,P,P,P)(d,conf,None,ints(0x3098,3,0x3038))
surf=fn("eglCreatePbufferSurface",P,P,P,P)(d,conf,ints(0x3057,1,0x3056,1,0x3038))
assert ctx and surf and fn("eglMakeCurrent",I,P,P,P,P)(d,surf,surf,ctx)
print(fn("glGetString",S,I)(0x1f01))

# Compile both sources exactly as supplied to the Android renderer.
root=Path("app/src/main/java/com/frameguide")
common=re.search('GRADE_GLSL = """(.*?)"""',(root/"Develop.kt").read_text(),re.S)[1]
def compile_program(source):
    program=fn("glCreateProgram",I)()
    file=(root/source).read_text()
    for name,kind in (("VERTEX",0x8b31),("FRAGMENT",0x8b30)):
        code=S(re.search(name+' = """(.*?)"""',file,re.S)[1].replace("$GRADE_GLSL",common).encode())
        shader=fn("glCreateShader",I,I)(kind)
        fn("glShaderSource",None,I,I,P,P)(shader,1,c.byref(code),None)
        fn("glCompileShader",None,I)(shader)
        status=I()
        fn("glGetShaderiv",None,I,I,P)(shader,0x8b81,c.byref(status))
        log=c.create_string_buffer(4096)
        fn("glGetShaderInfoLog",None,I,I,P,P)(shader,4096,None,log)
        assert status.value,log.value
        fn("glAttachShader",None,I,I)(program,shader)
    fn("glLinkProgram",None,I)(program)
    fn("glGetProgramiv",None,I,I,P)(program,0x8b82,c.byref(status))
    fn("glGetProgramInfoLog",None,I,I,P,P)(program,4096,None,log)
    assert status.value,log.value
    print("unmodified GLES shader compile and link OK")
    fn("glUseProgram",None,I)(program)


    return program

program=compile_program("LutPreview.kt")
def location(name):
    loc=fn("glGetUniformLocation",I,I,S)(program,name.encode())
    assert loc>=0
    return loc
uniform=fn("glUniform1i",None,I,I)
uniform(location("cameraImage"),0)
uniform(location("lut"),1)
ident=(F*16)(*[float(i%5==0) for i in range(16)])
fn("glUniformMatrix4fv",None,I,I,I,P)(location("matrix"),1,0,ident)
fn("glUniform3f",None,I,F,F,F)(location("low"),0,0,0)
fn("glUniform3f",None,I,F,F,F)(location("high"),1,1,1)
names=ints(0,0,0)
fn("glGenTextures",None,I,P)(3,names)


def bind(target,tex):
    fn("glBindTexture",None,I,I)(target,tex)
    param=fn("glTexParameteri",None,I,I,I)
    for p in (0x2800,0x2801):param(target,p,0x2601)
    for p in (0x2802,0x2803):param(target,p,0x812f)


# Supply an EGLImage as GL_TEXTURE_EXTERNAL_OES on unit 0.
bind(0x0de1,names[0])
pixel=c.c_ubyte*4
rgba=0x1908
fn("glTexImage2D",None,I,I,I,I,I,I,I,I,P)(0x0de1,0,rgba,1,1,0,rgba,0x1401,pixel(11,93,197,255))
image=fn("eglCreateImageKHR",P,P,P,I,P,P)(d,ctx,0x30b1,names[0],ints(0x30d2,1,0x3038))
assert image
bind(0x8d65,names[1])
fn("glEGLImageTargetTexture2DOES",None,I,P)(0x8d65,image)
fn("glActiveTexture",None,I)(0x84c1)
bind(0x806f,names[2])
fn("glTexParameteri",None,I,I,I)(0x806f,0x8072,0x812f)

# Unit 1 uses a 17-cube RGBA16F texture with red/blue swapped.
n=17
table=(F*(n**3*4))(*(v for b in range(n) for g in range(n) for r in range(n) for v in (b/16,g/16,r/16,1)))
fn("glTexImage3D",None,I,I,I,I,I,I,I,I,I,P)(0x806f,0,0x881a,n,n,n,0,rgba,0x1406,table)
for strength,want in [(0,[11,93,197,255]),(.5,[104,93,104,255]),(1,[197,93,11,255])]:
    fn("glUniform1f",None,I,F)(location("amount"),strength)
    fn("glDrawArrays",None,I,I,I)(4,0,3)
    out=pixel()
    fn("glReadPixels",None,I,I,I,I,I,I,P)(0,0,1,1,rgba,0x1401,out)
    err=fn("glGetError",I)()
    print("mix",strength,list(out),"GL error",hex(err))
    assert not err and list(out)==want

# Exercise asynchronous PBO readback and a real GPU completion fence. The Android
# implementation polls with zero timeout; this headless test bounds its retries.
import time
pbo=ints(0)
fn("glGenBuffers",None,I,P)(1,pbo)
fn("glBindBuffer",None,I,I)(0x88EB,pbo[0])  # GL_PIXEL_PACK_BUFFER
fn("glBufferData",None,I,c.c_ssize_t,P,I)(0x88EB,4,None,0x88E1)  # GL_STREAM_READ
fn("glUniform1f",None,I,F)(location("amount"),0)
fn("glDrawArrays",None,I,I,I)(4,0,3)
fn("glReadPixels",None,I,I,I,I,I,I,P)(0,0,1,1,rgba,0x1401,None)
fence=fn("glFenceSync",P,I,I)(0x9117,0)  # GL_SYNC_GPU_COMMANDS_COMPLETE
assert fence
fn("glFlush",None)()
wait=fn("glClientWaitSync",I,P,I,c.c_uint64)
for _ in range(100):
    status=wait(fence,0,0)
    if status in (0x911A,0x911C): break
    assert status==0x911B
    time.sleep(.005)
else: raise RuntimeError("PBO readback timed out")
mapped=fn("glMapBufferRange",P,I,c.c_ssize_t,c.c_ssize_t,I)(0x88EB,0,4,1)
assert mapped and list(c.string_at(mapped,4))==[11,93,197,255]
assert fn("glUnmapBuffer",I,I)(0x88EB)
fn("glDeleteSync",None,P)(fence)
fn("glBindBuffer",None,I,I)(0x88EB,0)
fn("glDeleteBuffers",None,I,P)(1,pbo)
assert fn("glGetError",I)()==0
print("PBO + non-blocking fence + mapped RGBA readback OK")

# A narrow 65-cube spike at index 3 vanishes if resampled at the 17-cube knots.
# Pixel r=11 samples it at weight 11*64/255-2. Compare both Android programs.
preview=program
photo=compile_program("PhotoGrade.kt")
table=(F*(65**3*4))()
for i in range(3,65**3,65): table[4*i]=1
fn("glTexImage3D",None,I,I,I,I,I,I,I,I,I,P)(0x806f,0,0x881a,65,65,65,0,rgba,0x1406,table)
results=[]
for program in (preview,photo):
    fn("glUseProgram",None,I)(program)
    if program==photo:
        uniform(location("photo"),0)
        uniform(location("lut"),1)
        fn("glUniform3f",None,I,F,F,F)(location("high"),1,1,1)
    fn("glUniform1f",None,I,F)(location("amount"),1)
    fn("glUniform4f",None,I,F,F,F,F)(location("light"),.25,0,0,0)
    fn("glUniform3f",None,I,F,F,F)(location("chroma"),0,0,0)
    fn("glDrawArrays",None,I,I,I)(4,0,3)
    fn("glReadPixels",None,I,I,I,I,I,I,P)(0,0,1,1,rgba,0x1401,out)
    results.append(list(out))
assert results[0] == results[1] and all(abs(v-w)<=1 for v,w in zip(results[0],[210,16,16,255])),results
print("65-cube spike with tone, preview / photo:",results)

# Exercise mixed settings and clipped channels with distinct input pixels.
# The reference evaluates the analytic spike above, independently of the shader.
import random
rng = random.Random(310)
peak = 0
for i in range(48):
    rgb = [rng.randrange(256) for _ in range(3)]
    if i < 24:
        rgb[0] = 8 + i % 9
    amount = (i % 5)/4
    tone = [rng.uniform(-1, 1) for _ in range(7)]
    light, contrast, hi, lo, sat, warm, tint = tone
    mapped = max(0, 1-abs(rgb[0]*64/255-3))
    mixed = [v/255*(1-amount)+val*amount for v, val in zip(rgb, [mapped,0,0])]
    y = sum(x*k for x,k in zip(mixed, [.2126,.7152,.0722]))
    delta = light*.25+(lo*(1-y)**2+hi*y*y)*.3
    expected = [round(255*min(1,max(0,(y+(x-y)*(1+sat)-.5)*(1+.7*contrast)+.5+delta+.12*bias)))
                for x,bias in zip(mixed,[warm,-tint,-warm])] + [255]
    fn("glActiveTexture",None,I)(0x84c0)
    fn("glTexSubImage2D",None,I,I,I,I,I,I,I,I,P)(0x0de1,0,0,0,1,1,rgba,0x1401,pixel(*rgb,255))
    pair = []
    for program in (preview,photo):
        fn("glUseProgram",None,I)(program)
        fn("glUniform1f",None,I,F)(location("amount"),amount)
        fn("glUniform4f",None,I,F,F,F,F)(location("light"),*tone[:4])
        fn("glUniform3f",None,I,F,F,F)(location("chroma"),*tone[4:])
        fn("glDrawArrays",None,I,I,I)(4,0,3)
        fn("glReadPixels",None,I,I,I,I,I,I,P)(0,0,1,1,rgba,0x1401,out)
        pair.append(list(out))
        peak = max(peak, max(abs(a-b) for a,b in zip(expected,out)))
    assert pair[0] == pair[1] and peak <= 1 and not fn("glGetError",I)(), (i,pair,expected)
print("48 mixed tone cases matched, maximum reference channel error:",peak)

fn("eglMakeCurrent",I,P,P,P,P)(d,None,None,None)
fn("eglDestroyImageKHR",I,P,P)(d,image)
fn("eglDestroySurface",I,P,P)(d,surf)
fn("eglDestroyContext",I,P,P)(d,ctx)
fn("eglTerminate",I,P)(d)
