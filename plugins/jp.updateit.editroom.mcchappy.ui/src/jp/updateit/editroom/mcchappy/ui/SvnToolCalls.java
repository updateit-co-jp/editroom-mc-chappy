package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import jp.updateit.editroom.mcchappy.core.*;
import jp.updateit.editroom.mcchappy.core.svn.*;

/** Single authority boundary for Eclipse SVN calls, independent of View state. */
final class SvnToolCalls {
    private static final AtomicInteger SEQUENCE=new AtomicInteger();
    private static final ThreadPoolExecutor EXECUTOR=new ThreadPoolExecutor(2,2,30,TimeUnit.SECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(16),r->{Thread t=new Thread(r,"codex-svn-"+SEQUENCE.incrementAndGet());t.setDaemon(true);return t;});
    private SvnToolCalls() { }
    static void shutdown() { EXECUTOR.shutdownNow(); }
    static boolean handles(ServerRequest r) {return r!=null&&"item/tool/call".equals(r.method())&&SvnOperation.NAMESPACE.equals(JsonValues.string(r.params().get("namespace")));}
    static CompletableFuture<Object> handle(ProjectScope scope, boolean allowedAtStart,SvnCallRegistry calls,ServerRequest server) {
        CompletableFuture<Object> response=new CompletableFuture<>();
        try {
            SvnRequest request=SvnRequestParser.parse(JsonValues.string(server.params().get("tool")),JsonValues.object(server.params().get("arguments")));
            SvnCallRegistry.Call call=calls.register();
            call.onCancel(()->response.complete(reply(false,"SVN operation cancelled; a submitted commit may have an unknown outcome")));
            long timeout=request.operation().readOnly()?120:600;
            try {
                call.attach(EXECUTOR.submit(()->{
                    try(call) {
                        List<Path> paths=new ArrayList<>(); Path path=null;
                        if(request.operation().readOnly())path=resolve(scope,request.rawPath(),false);
                        else {
                            if(!allowedAtStart||!CodexPlugin.requireDefault().getPreferenceStore().getBoolean(PreferenceConstants.SVN_ALLOW_COMMIT))throw new SvnToolException("SVN commit is disabled in Preferences");
                            for(String raw:request.rawPaths()) paths.add(resolve(scope,raw,true));

                        }
                        String backend=CodexPlugin.requireDefault().getPreferenceStore().getString(PreferenceConstants.SVN_BACKEND);
                        SvnExecutionContext context=new SvnExecutionContext(call::cancelled,Instant.now().plusSeconds(timeout),
                                (uri,realm)->{throw new SvnToolException("SVN authentication required; configure credentials in Eclipse");}, FileChangeSupport::workspaceCharset);
                        context.checkActive();
                        if (!request.operation().readOnly()) {
                            SvnCommitGuard.validate(scope, paths, (r,c)->SvnBackendSupport.execute(backend,r,c),context);
                            if (!CodexPlugin.requireDefault().getPreferenceStore().getBoolean(PreferenceConstants.SVN_ALLOW_COMMIT))
                                throw new SvnToolException("SVN commit was disabled before execution");
                        }
                        SvnResolvedRequest resolved = new SvnResolvedRequest(request,path,paths);
                        SvnBackend.Execution execution = SvnBackendSupport.executeWithLabel(backend, resolved, context);
                        context.checkActive(); response.complete(reply(true,SvnResultFormatter.format(execution.result(),resolved,execution.label())));
                    } catch(Exception e) {response.complete(reply(false,e instanceof SvnToolException?e.getMessage():"SVN operation failed; check Eclipse Error Log"));}
                }));
                response.completeOnTimeout(reply(false,"SVN operation timed out; commit outcome may be unknown"),timeout,TimeUnit.SECONDS)
                        .whenComplete((v,e)->call.cancel());
            } catch(RuntimeException e) {call.close();throw e;}
        } catch(Exception e) {response.complete(reply(false,e.getMessage()));}
        return response;
    }
    static Path resolve(ProjectScope scope,String raw,boolean write) throws Exception {
        Path path=write?BackgroundEclipseToolCalls.scopedPathBeforeNormalization(raw,scope):BackgroundEclipseToolCalls.scopedPath(raw,scope);
        if(path==null || !(write?scope.allowsWrite(path):scope.allowsWorkspaceRead(path)))throw new SvnToolException("SVN path is outside the turn's project scope");
        if(write) {
            // Keep the explicit commit path; canonicalizing links would silently select their targets.
            SvnCommitGuard.requireNonLinkedPath(path);
            Path normalized=path.normalize();
            SvnCommitGuard.requireNonLinkedPath(normalized);
            return normalized;
        }
        Path ancestor=path;List<Path> missing=new ArrayList<>();
        while(!Files.exists(ancestor,java.nio.file.LinkOption.NOFOLLOW_LINKS)) {missing.add(ancestor.getFileName());ancestor=ancestor.getParent();if(ancestor==null)throw new SvnToolException("Missing SVN path");}
        Path real=ancestor.toRealPath();for(int i=missing.size()-1;i>=0;i--)real=real.resolve(missing.get(i));
        if(!scope.allowsWorkspaceRead(real))throw new SvnToolException("SVN link target is outside the turn's project scope");
        return real;
    }
    private static Map<String,Object> reply(boolean success,String text) {return Map.of("success",success,"contentItems",List.of(Map.of("type","inputText","text",text==null?"SVN operation failed":text)));}
}
