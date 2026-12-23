package jp.updateit.editroom.mcchappy.svn.cli;

import java.util.Hashtable;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import jp.updateit.editroom.mcchappy.core.svn.SvnBackend;

public final class SvnCliPlugin implements BundleActivator {
    private ServiceRegistration<SvnBackend> registration;
    private ServiceRegistration<SvnBackend> subclipseRegistration;
    @Override public void start(BundleContext context) {
        Hashtable<String,String> properties=new Hashtable<>();properties.put(SvnBackend.SERVICE_PROPERTY,"cli");
        registration=context.registerService(SvnBackend.class,new SvnCliBackend(context.getBundle()),properties);
        Hashtable<String,String> subclipseProperties=new Hashtable<>();subclipseProperties.put(SvnBackend.SERVICE_PROPERTY,"subclipse");
        subclipseRegistration=context.registerService(SvnBackend.class,new SubclipseBackend(),subclipseProperties);
    }
    @Override public void stop(BundleContext context) {
        if(subclipseRegistration!=null)subclipseRegistration.unregister();
        if(registration!=null)registration.unregister();
    }
}
