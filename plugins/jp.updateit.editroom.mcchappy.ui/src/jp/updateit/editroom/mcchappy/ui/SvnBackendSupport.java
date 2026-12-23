package jp.updateit.editroom.mcchappy.ui;

import java.util.Map;
import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;
import org.osgi.framework.ServiceReference;
import jp.updateit.editroom.mcchappy.core.svn.*;

/** Selects one explicitly configured service, never another backend or PATH. */
final class SvnBackendSupport {
    static final Map<String,String> BUNDLES=Map.of("subclipse","jp.updateit.editroom.mcchappy.svn.cli","cli","jp.updateit.editroom.mcchappy.svn.cli");
    private SvnBackendSupport() { }
    static SvnAvailability availability(String id) {
        try { return withBackend(id, SvnBackend::availability); }
        catch (SvnToolException e) { return new SvnAvailability(false, "", e.getMessage()); }
    }
    static boolean downloadSupported() {
        try { return withBackend("cli", backend -> backend instanceof SvnManagedBackend managed && managed.downloadSupported()); }
        catch (SvnToolException e) { return false; }
    }
    static void install(SvnManagedBackend.Progress progress) throws SvnToolException {
        withBackend("cli", backend -> {
            if (!(backend instanceof SvnManagedBackend managed)) throw new SvnToolException("Install the complete Codex SVN feature first");
            managed.install(progress); return null;
        });
    }
    static SvnResult execute(String id,SvnResolvedRequest request,SvnExecutionContext context) throws SvnToolException {
        return executeWithLabel(id, request, context).result();
    }
    static SvnBackend.Execution executeWithLabel(String id, SvnResolvedRequest request, SvnExecutionContext context) throws SvnToolException {
        return withBackend(id, backend -> {
            SvnAvailability a = backend.availability();
            if (!a.available()) throw new SvnToolException(a.reason());
            return backend.executeWithLabel(request, context);
        });
    }
    @FunctionalInterface private interface BackendAction<T> { T run(SvnBackend backend) throws Exception; }
    private static <T> T withBackend(String id, BackendAction<T> action) throws SvnToolException {
        String bundleId=BUNDLES.get(id);
        if(bundleId==null) throw new SvnToolException("Unknown SVN backend; choose one in Preferences > MC-Chappy > SVN");
        Bundle bundle=Platform.getBundle(bundleId);
        if(bundle==null) throw new SvnToolException("SVN backend is not installed: "+id+". Choose another backend in Preferences > MC-Chappy > SVN.");
        try {
            bundle.start(Bundle.START_TRANSIENT);
            var ctx=bundle.getBundleContext();
            if(ctx==null) throw new SvnToolException("SVN backend failed to start: "+id);
            for(ServiceReference<SvnBackend> ref:ctx.getServiceReferences(SvnBackend.class,"("+SvnBackend.SERVICE_PROPERTY+"="+id+")")) {
                SvnBackend backend=ctx.getService(ref);
                if(backend==null)continue;
                try {
                    return action.run(backend);
                } finally {ctx.ungetService(ref);}
            }
            throw new SvnToolException("SVN backend service unavailable: "+id);
        } catch(SvnToolException e) {throw e;}
        catch(java.util.concurrent.CancellationException e) {throw e;}
        catch(Exception | LinkageError e) {throw new SvnToolException("SVN backend failed: " + e.getMessage(),e);}
    }
}
