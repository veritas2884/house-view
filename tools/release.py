"""Package only reviewed files listed in the Git index plus the two generated pages."""
from pathlib import Path
from hashlib import sha256
import subprocess
import zipfile
from build import ROOT, OUT, build

def release():
    build()
    tracked = subprocess.check_output(['git','ls-files','-z'], cwd=ROOT).decode().strip('\0').split('\0')
    allowed = {'README.md','Start here.md','AI_SETUP.md','house-view.js','site/sycamore.png'}
    for key in tracked:
        if key.startswith(('clients/','gateway/')) and not key.endswith('.gitignore'):
            if Path(key).suffix not in {
                '.md','.kt','.kts','.swift','.sh','.py','.xml','.entitlements','.service',
                '.json','.txt','.yml','.properties'
            }:
                raise ValueError('Unexpected file in release input')
            allowed.add(key)
    package = OUT/'House-View-Setup.zip'
    sources = {key:ROOT/key for key in sorted(allowed)}
    for name in ['Try House View.html','Set up House View.html']:
        sources[name]=OUT/name
    if not {'gateway/setup_home.py','clients/README.md','clients/demo/Birch.json'} <= sources.keys():
        raise ValueError('Incomplete package')
    with zipfile.ZipFile(package,'w',compression=zipfile.ZIP_DEFLATED) as z:
        for name,src in sources.items():
            if src.is_symlink() or ROOT not in src.resolve().parents:
                raise ValueError('Outside package')
            # Keep the package independent of checkout times and local file modes.
            info = zipfile.ZipInfo(name)
            info.create_system = 3
            info.external_attr = (0o100755 if name.endswith('.sh') else 0o100644) << 16
            z.writestr(info, src.read_bytes(), compress_type=zipfile.ZIP_DEFLATED)
    with zipfile.ZipFile(package) as z:
        if z.testzip() is not None or set(z.namelist())!=set(sources):
            raise ValueError('ZIP verification failed')
    (OUT/'SHA256SUMS.txt').write_text(sha256(package.read_bytes()).hexdigest()+'  '+package.name+'\n')
    print('ZIP verified, files',len(sources),'bytes',package.stat().st_size)
if __name__=='__main__':release()
