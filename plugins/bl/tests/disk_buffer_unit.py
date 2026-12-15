"""Run the BL disk cache against a throwaway directory on a desktop JVM."""
import os
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[3]
java_home = os.environ.get('JAVA_HOME')
java = Path(java_home) / 'bin' if java_home else Path()
src = root / 'plugins/bl/src/xiao/bu/channel/bl'
deps = root / '.codex-tmp/bl/build'
with tempfile.TemporaryDirectory() as folder:
    stub = Path(folder) / 'Context.java'
    stub.write_text('package android.content; public abstract class Context { public abstract java.io.File getCacheDir(); }')
    cp = os.pathsep.join([folder, str(deps / 'okhttp.jar'), str(deps / 'okio.jar')])
    subprocess.run([java / 'javac', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-cp', cp,
                    '-d', folder, stub, src / 'BlDiskBuffer.java', src / 'BlMediaRange.java',
                    Path(__file__).with_name('DiskBufferTest.java')], check=True)
    subprocess.run([java / 'java', '-cp', cp, 'xiao.bu.channel.bl.DiskBufferTest', folder], check=True)
