import glob, pathlib, struct, zipfile, subprocess, shutil, os
apks=glob.glob('app/build/outputs/apk/debug/*.apk')
assert apks, 'No APK found'
lines=[]
for apk in apks:
    with zipfile.ZipFile(apk) as z:
        for name in z.namelist():
            if not name.endswith('.so') or not name.startswith('lib/'): continue
            data=z.read(name)
            assert data[:4]==b'\x7fELF', name
            endian='<' if data[5]==1 else '>'
            is64=data[4]==2
            offset=struct.unpack_from(endian+('Q' if is64 else 'I'),data,32 if is64 else 28)[0]
            entsize,count=struct.unpack_from(endian+'HH',data,54 if is64 else 42)
            alignments=[]
            for i in range(count):
                pos=offset+i*entsize
                typ=struct.unpack_from(endian+'I',data,pos)[0]
                if typ==1:
                    alignments.append(struct.unpack_from(endian+('Q' if is64 else 'I'),data,pos+(48 if is64 else 28))[0])
            ok=bool(alignments) and min(alignments)>=16384
            lines.append(f'{name}: PT_LOAD alignments {alignments} - {"PASS" if ok else "FAIL"}')
    sdk=os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or ''
    tools=sorted(glob.glob(sdk+'/build-tools/*/zipalign'),reverse=True)
    if tools:
        result=subprocess.run([tools[0],'-c','-P','16','4',apk],capture_output=True,text=True)
        lines.append(f'APK zipalign 16KB: {"PASS" if result.returncode==0 else "FAIL"}')
    else:
        lines.append('APK zipalign 16KB: NOT CHECKED (tool unavailable)')
report='\n'.join(lines)+'\n'
pathlib.Path('native-alignment.txt').write_text(report)
print(report)
if any('FAIL' in line for line in lines):
    print('::warning::16KB native alignment failed; inspect report before release')
