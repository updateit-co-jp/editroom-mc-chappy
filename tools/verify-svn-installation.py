#!/usr/bin/env python3
"""Offline regression for runtime management and real SVN service/bridge wiring.

Optional arguments: original VisualSVN x64 ZIP, original ARM64 ZIP.
The OSGi/Subclipse fixture isolates lifecycle and API routing; it does not certify native JavaHL.
"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parent.parent
CORE = ROOT / '.standalone-build/classes'
SOURCES = {
    'org/eclipse/core/runtime/Platform.java': '''package org.eclipse.core.runtime;
public final class Platform {
 public static final java.util.Map<String,org.osgi.framework.Bundle> bundles=new java.util.concurrent.ConcurrentHashMap<>();
 public static org.osgi.framework.Bundle getBundle(String id){return bundles.get(id);}
}''',
    'org/osgi/framework/Bundle.java': '''package org.osgi.framework;
public final class Bundle {
 public static final int START_TRANSIENT=1; public Runnable startAction; private boolean started;
 private final BundleContext context=new BundleContext();
 public synchronized void start(int mode){if(!started){started=true;if(startAction!=null)startAction.run();}}
 public Class<?> loadClass(String name)throws ClassNotFoundException{return Class.forName(name);}
 public String getVersion(){return "4.3.0";}
 public BundleContext getBundleContext(){return context;}
}''',
    'org/osgi/framework/BundleActivator.java': '''package org.osgi.framework;
public interface BundleActivator {void start(BundleContext c);void stop(BundleContext c);}''',
    'org/osgi/framework/BundleContext.java': '''package org.osgi.framework;
public final class BundleContext {
 public final java.util.List<ServiceReference<?>> services=new java.util.ArrayList<>();
 public final java.util.concurrent.atomic.AtomicInteger gets=new java.util.concurrent.atomic.AtomicInteger(),ungets=new java.util.concurrent.atomic.AtomicInteger();
 public Bundle getBundle(){return new Bundle();}
 public <T> ServiceRegistration<T> registerService(Class<T> type,T value,java.util.Dictionary<String,?> props){
  ServiceReference<T> ref=new ServiceReference<>(value,props.get("codex.svn.backend").toString());services.add(ref);return ()->services.remove(ref);
 }
 public <T> java.util.Collection<ServiceReference<T>> getServiceReferences(Class<T> type,String filter){
  java.util.List<ServiceReference<T>> result=new java.util.ArrayList<>();
  for(ServiceReference<?> ref:services)if(filter.equals("(codex.svn.backend="+ref.id()+")"))result.add(cast(ref));return result;
 }
 @SuppressWarnings("unchecked") private static <T> ServiceReference<T> cast(ServiceReference<?> ref){return (ServiceReference<T>)ref;}
 public <T> T getService(ServiceReference<T> ref){gets.incrementAndGet();return ref.value();}
 public boolean ungetService(ServiceReference<?> ref){ungets.incrementAndGet();return true;}
}''',
    'org/osgi/framework/ServiceReference.java': '''package org.osgi.framework;
public record ServiceReference<T>(T value,String id){}''',
    'org/osgi/framework/ServiceRegistration.java': '''package org.osgi.framework;
public interface ServiceRegistration<T>{void unregister();}''',
    'org/tigris/subversion/subclipse/core/SVNProviderPlugin.java': '''package org.tigris.subversion.subclipse.core;
public final class SVNProviderPlugin {
 public static Object client;public static final java.util.concurrent.atomic.AtomicInteger returned=new java.util.concurrent.atomic.AtomicInteger();
 private static final SVNProviderPlugin INSTANCE=new SVNProviderPlugin();
 public static SVNProviderPlugin getPlugin(){return INSTANCE;}
 public Object getSVNClient(){return client;}
 public Manager getSVNClientManager(){return new Manager();}
 public static final class Manager{public void returnSVNClient(Object adapter){returned.incrementAndGet();}}
}''',
    'jp/updateit/subclipse/core/SVNProviderPlugin.java': '''package jp.updateit.subclipse.core;
public final class SVNProviderPlugin {
 public static Object client;public static final java.util.concurrent.atomic.AtomicInteger returned=new java.util.concurrent.atomic.AtomicInteger();
 private static final SVNProviderPlugin INSTANCE=new SVNProviderPlugin();
 public static SVNProviderPlugin getPlugin(){return INSTANCE;}
 public Object getSVNClient(){if(client==null)throw new IllegalStateException("JavaHL is required");return client;}
 public Manager getSVNClientManager(){return new Manager();}
 public static final class Manager{public void returnSVNClient(Object adapter){returned.incrementAndGet();}}
}''',
    'org/tigris/subversion/svnclientadapter/SVNRevision.java': '''package org.tigris.subversion.svnclientadapter;
public class SVNRevision {
 private final String name;private SVNRevision(String value){name=value;}public String toString(){return name;}
 public static final SVNRevision HEAD=new SVNRevision("HEAD"),BASE=new SVNRevision("BASE"),COMMITTED=new SVNRevision("COMMITTED"),PREVIOUS=new SVNRevision("PREVIOUS"),WORKING=new SVNRevision("WORKING");
 public static final class Number extends SVNRevision{public Number(long n){super(Long.toString(n));}}
 public static final class DateSpec extends SVNRevision{public DateSpec(java.util.Date date){super(date.toString());}}
}''',
    'org/tigris/subversion/svnclientadapter/SVNUrl.java': '''package org.tigris.subversion.svnclientadapter;
public final class SVNUrl {private final String value;public SVNUrl(String value){this.value=value;}public String toString(){return value;}}''',
    'org/tigris/subversion/svnclientadapter/utils/Depth.java': '''package org.tigris.subversion.svnclientadapter.utils;
public final class Depth {public static final int infinity=5;}''',
    # Native execution is tested separately; this fixture exercises the real activator registration.
    'jp/updateit/editroom/mcchappy/svn/cli/SvnCliBackend.java': '''package jp.updateit.editroom.mcchappy.svn.cli;
import jp.updateit.editroom.mcchappy.core.svn.*;
public final class SvnCliBackend implements SvnBackend {
 public SvnCliBackend(org.osgi.framework.Bundle bundle){} public String id(){return "cli";}
 public SvnAvailability availability(){return new SvnAvailability(false,"","fixture: not installed");}
 public SvnResult execute(SvnResolvedRequest r,SvnExecutionContext c)throws SvnToolException{throw new SvnToolException("fixture");}
}''',
}

with tempfile.TemporaryDirectory(prefix='codex-svn-management-') as temp:
    work = Path(temp)
    files = []
    for name, source in SOURCES.items():
        path = work / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(source)
        files.append(str(path))
    files += [str(ROOT / path) for path in (
        'plugins/jp.updateit.editroom.mcchappy.svn.cli/src/jp/updateit/editroom/mcchappy/svn/cli/SvnCliPlugin.java',
        'plugins/jp.updateit.editroom.mcchappy.svn.cli/src/jp/updateit/editroom/mcchappy/svn/cli/SubclipseBackend.java',
        'plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/SvnBackendSupport.java',
        'standalone/smoke/SvnBackendAvailabilityTestMain.java',
        'standalone/smoke/SvnCliInstallerTestMain.java',
        'standalone/smoke/SvnInternalDiffTestMain.java',
    )]
    classes = work / 'classes'
    subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-cp', str(CORE), '-d', str(classes), *files], check=True)
    cp = os.pathsep.join((str(classes), str(CORE)))
    subprocess.run(['java', '-cp', cp, 'jp.updateit.editroom.mcchappy.ui.SvnBackendAvailabilityTestMain'], check=True)
    subprocess.run(['java', '-cp', cp, 'jp.updateit.editroom.mcchappy.core.svn.SvnInternalDiffTestMain'], check=True)
    subprocess.run(['java', '-cp', cp, 'jp.updateit.editroom.mcchappy.core.svn.SvnCliInstallerTestMain', *sys.argv[1:]], check=True)
