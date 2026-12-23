#!/usr/bin/env python3
"""Reproduce footer placement using a supplied old or current production renderer.
Run verify-chat-renderer first to compile the normal dependencies/widget doubles.
"""
from pathlib import Path
import argparse
import os
import subprocess
import tempfile
ROOT=Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser()
parser.add_argument('--source',type=Path,default=ROOT/'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ChatTranscriptRenderer.java')
parser.add_argument('--expect-old-order',action='store_true')
args=parser.parse_args()
cp=os.pathsep.join(str(ROOT/p) for p in ('.chat-renderer-build/classes','.standalone-build/classes'))
with tempfile.TemporaryDirectory(prefix='footer-order-') as tmp:
    source=Path(tmp)/'ChatTranscriptRenderer.java';source.write_bytes(args.source.read_bytes())
    subprocess.run(['javac','--release','21','-encoding','UTF-8','-Xlint:all','-Werror','-cp',cp,'-d',tmp,
        str(source),str(ROOT/'standalone/smoke/ThinkingFooterReproMain.java')],check=True)
    command=['java','-cp',tmp+os.pathsep+cp,'jp.updateit.editroom.mcchappy.ui.ThinkingFooterReproMain']
    if args.expect_old_order:command.append('--expect-old-order')
    subprocess.run(command,check=True)
