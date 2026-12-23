package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ServerRequest;

/** Real SVN dispatcher against an explicitly unavailable OSGi backend double. */
public final class SvnToolCallsTestMain {
    private SvnToolCallsTestMain() { }
    public static void main(String[] args) throws Exception {
        Path workspace=Files.createTempDirectory("codex-svn-dispatch-").toRealPath();
        Path project=Files.createDirectories(workspace.resolve("project"));
        Path file=Files.writeString(project.resolve("a.txt"),"unchanged");
        ProjectScope scope=new ProjectScope(workspace,List.of(new ProjectScope.ProjectRoot("project",project)),true,false);
        try {
            reject(scope,"update",Map.of("path",file.toString()),false,"Unknown");
            reject(scope,"log",Map.of("path",file.toString(),"command","svn update"),false,"unsupported");
            reject(scope,"log",Map.of("path","https://server/repository"),false,"argument");
            reject(scope,"commit",Map.of("paths",List.of(file.toString()),"message","test"),false,"disabled");
            reject(scope,"commit",Map.of("paths",List.of(file.toString()),"message","test"),true,"disabled");
            reject(scope,"log",Map.of("path",workspace.getParent().toString()),false,"scope");
            reject(scope,"log",Map.of("path",workspace.getParent().toString(),"url","^/"),false,"scope");
            reject(scope,"status",Map.of("path",file.toString(),"url","^/"),false,"unsupported");
            reject(scope,"commit",Map.of("paths",List.of(file.toString()),"message","test","url","^/"),false,"unsupported");
            SvnCallRegistry closed=new SvnCallRegistry();closed.cancelAll();
            Object response=SvnToolCalls.handle(scope,false,closed,request("log",Map.of("path",file.toString()))).get(2,TimeUnit.SECONDS);
            if(!Boolean.FALSE.equals(((Map<?,?>)response).get("success")))throw new AssertionError("closed turn accepted a tool");
            SvnCallRegistry registry=new SvnCallRegistry();var call=registry.register();var notice=new java.util.concurrent.CompletableFuture<Boolean>();
            call.onCancel(()->notice.complete(true));registry.cancelAll();
            if(!call.cancelled()||!notice.get(2,TimeUnit.SECONDS))throw new AssertionError("cancel not propagated");
            if(!Files.readString(file).equals("unchanged"))throw new AssertionError("dispatcher mutated file");
            System.out.println("SVN DISPATCH / COMMIT FLAG / SCOPE / TURN CANCELLATION TESTS PASSED");
        } finally {SvnToolCalls.shutdown();Files.deleteIfExists(file);Files.deleteIfExists(project);Files.deleteIfExists(workspace);}
    }
    private static ServerRequest request(String tool,Map<String,Object> arguments) {
        return new ServerRequest(1,"item/tool/call",Map.of("namespace","eclipse_svn","tool",tool,"arguments",arguments));
    }
    private static void reject(ProjectScope scope,String tool,Map<String,Object> arguments,boolean turnFlag,String fragment) throws Exception {
        var calls=new SvnCallRegistry();
        try {
            Object result=SvnToolCalls.handle(scope,turnFlag,calls,request(tool,arguments)).get(5,TimeUnit.SECONDS);
            Map<?,?> reply=(Map<?,?>)result;
            if(!Boolean.FALSE.equals(reply.get("success"))||!result.toString().contains(fragment))throw new AssertionError(result);
        } finally {calls.cancelAll();}
    }
}
