package jp.updateit.editroom.mcchappy.ui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import jp.updateit.editroom.mcchappy.core.ProjectScope;
import jp.updateit.editroom.mcchappy.core.ServerRequest;
import jp.updateit.editroom.mcchappy.core.svn.*;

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
            checkCommitPaths(scope,project,file);
            checkCliFileExternals(scope,project,file);
            SvnCallRegistry closed=new SvnCallRegistry();closed.cancelAll();
            Object response=SvnToolCalls.handle(scope,false,closed,request("log",Map.of("path",file.toString()))).get(2,TimeUnit.SECONDS);
            if(!Boolean.FALSE.equals(((Map<?,?>)response).get("success")))throw new AssertionError("closed turn accepted a tool");
            SvnCallRegistry registry=new SvnCallRegistry();var call=registry.register();var notice=new java.util.concurrent.CompletableFuture<Boolean>();
            call.onCancel(()->notice.complete(true));registry.cancelAll();
            if(!call.cancelled()||!notice.get(2,TimeUnit.SECONDS))throw new AssertionError("cancel not propagated");
            if(!Files.readString(file).equals("unchanged"))throw new AssertionError("dispatcher mutated file");
            System.out.println("SVN DISPATCH / COMMIT FLAG / SCOPE / TURN CANCELLATION TESTS PASSED");
        } finally {
            SvnToolCalls.shutdown();
            try(var entries=Files.walk(workspace)) {
                for(Path path:entries.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            }
        }
    }
    private static void checkCommitPaths(ProjectScope scope,Path project,Path file) throws Exception {
        Path sub=Files.createDirectory(project.resolve("sub"));
        Path child=Files.writeString(sub.resolve("child.txt"),"child");
        Path deleted=project.resolve("deleted.txt");
        if(!file.equals(SvnToolCalls.resolve(scope,"/project/a.txt",true))
                ||!file.equals(SvnToolCalls.resolve(scope,file.toString(),true))
                ||!file.equals(SvnToolCalls.resolve(scope,"project/sub/../a.txt",true))
                ||!deleted.equals(SvnToolCalls.resolve(scope,"project/deleted.txt",true)))
            throw new AssertionError("ordinary paths or scheduled deletion must retain their identity");
        var context=new SvnExecutionContext(()->false,Instant.now().plusSeconds(30),(url,realm)->null,path->java.nio.charset.StandardCharsets.UTF_8);
        SvnCommitGuard.Reader reader=(request,c)->mockRead(project,request);
        SvnCommitGuard.validate(scope,List.of(file,deleted),reader,context);
        Path alias=project.resolve("alias.txt"),dirAlias=project.resolve("dir-alias"),outside=Files.writeString(scope.workspaceRoot().resolve("outside.txt"),"outside");
        Path outsideAlias=project.resolve("outside-link.txt"),dangling=project.resolve("dangling.txt"),changed=Files.writeString(project.resolve("changed.txt"),"changed");
        try {
            Files.createSymbolicLink(alias,file.getFileName());
            Files.createSymbolicLink(dirAlias,sub.getFileName());
            Files.createSymbolicLink(outsideAlias,outside);
            Files.createSymbolicLink(dangling,project.resolve("missing.txt"));
        } catch(UnsupportedOperationException | SecurityException | IOException unavailable) {
            System.out.println("SVN LINK PATH REGRESSION TEST SKIPPED: "+unavailable.getClass().getSimpleName());
            return;
        }
        rejectResolve(scope,"project/alias.txt","symbolic link");
        rejectResolve(scope,alias.toString(),"symbolic link");
        rejectResolve(scope,"project/dir-alias/child.txt","symbolic link");
        rejectResolve(scope,"project/dir-alias/../a.txt","symbolic link");
        rejectResolve(scope,"project/outside-link.txt","scope");
        rejectResolve(scope,"project/dangling.txt","scope");
        if(!file.equals(SvnToolCalls.resolve(scope,"project/alias.txt",false))
                ||!child.equals(SvnToolCalls.resolve(scope,"project/dir-alias/child.txt",false)))
            throw new AssertionError("read-only paths must retain existing resolution");
        AtomicInteger calls=new AtomicInteger();
        try {
            SvnCommitGuard.validate(scope,List.of(file,dirAlias.resolve("child.txt")),(r,c)->{
                calls.incrementAndGet();return reader.read(r,c);
            },context);
            throw new AssertionError("guard accepted a parent link");
        } catch(SvnToolException expected) {
            if(!expected.getMessage().contains("symbolic link")||calls.get()!=0)throw new AssertionError(expected);
        }
        try {
            SvnCommitGuard.validate(scope,List.of(changed),(r,c)->{
                if(r.request().operation()==SvnOperation.STATUS) {
                    try {Files.delete(changed);Files.createSymbolicLink(changed,file.getFileName());}
                    catch(IOException e){throw new AssertionError(e);}
                }
                return reader.read(r,c);
            },context);
            throw new AssertionError("guard accepted a path replaced with a link during validation");
        } catch(SvnToolException expected) {
            if(!expected.getMessage().contains("symbolic link"))throw new AssertionError(expected);
        }
        // Both configured backends are unavailable doubles: no real SVN command can run.
        // Rejection must occur BEFORE the double is queried, even with multiple targets.
        var prefs=CodexPlugin.requireDefault().getPreferenceStore();
        prefs.setValue(PreferenceConstants.SVN_ALLOW_COMMIT,true);
        try {
            for(String backend:List.of("cli","subclipse")) {
                prefs.setValue(PreferenceConstants.SVN_BACKEND,backend);
                reject(scope,"commit",Map.of("paths",List.of("project/a.txt","project/alias.txt"),"message","test"),true,"symbolic link");
                reject(scope,"commit",Map.of("paths",List.of("project/dir-alias/child.txt"),"message","test"),true,"symbolic link");
                reject(scope,"commit",Map.of("paths",List.of("project/outside-link.txt"),"message","test"),true,"scope");
                reject(scope,"commit",Map.of("paths",List.of("project/a.txt"),"message","test"),true,"No host SVN backend");
                reject(scope,"commit",Map.of("paths",List.of("project/alias.txt"),"message","test"),false,"disabled");
            }
        } finally {
            prefs.setValue(PreferenceConstants.SVN_ALLOW_COMMIT,false);
            prefs.setValue(PreferenceConstants.SVN_BACKEND,"");
        }
        System.out.println("SVN COMMIT LINK PATH / PARENT LINK / PATH RECHECK / EXPLICIT FILE / DELETE / SCOPE TESTS PASSED");
    }
    /** Use the independent XML file-external attribute emitted by svn status --xml. No SVN tool is invoked. */
    private static void checkCliFileExternals(ProjectScope scope,Path project,Path file) throws Exception {
        record Case(String item,String props,String attributes,boolean external,boolean switched,boolean accepted) { }
        var cases=List.of(
                new Case("modified","none","",false,false,true),
                new Case("modified","none"," file-external='false'",false,false,true),
                new Case("modified","none"," file-external='true'",true,false,false),
                new Case("normal","modified"," file-external='true'",true,false,false),
                new Case("external","none","",true,false,false),
                new Case("modified","none"," switched='true'",false,true,false),
                new Case("modified","none"," switched='true' file-external='true'",true,true,false));
        var context=new SvnExecutionContext(()->false,Instant.now().plusSeconds(30),(url,realm)->null,path->java.nio.charset.StandardCharsets.UTF_8);
        for(var test:cases) {
            String xml="<status><target path='a.txt'><entry path='a.txt'><wc-status item='"+test.item()
                    +"' props='"+test.props()+"' revision='1'"+test.attributes()+"/></entry></target></status>";
            var state=(SvnResult.StatusResult)SvnCliXmlParser.parse(SvnOperation.STATUS,
                    xml.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var entry=state.entries().getFirst();
            if(entry.external()!=test.external()||entry.switched()!=test.switched())
                throw new AssertionError("CLI XML external or switched flag: "+test);
            try {
                SvnCommitGuard.validate(scope,List.of(file),(request,c)->request.request().operation()==SvnOperation.STATUS
                        ?state:mockRead(project,request),context);
                if(!test.accepted())throw new AssertionError("Guard accepted external or switched target: "+test);
            } catch(SvnToolException rejected) {
                if(test.accepted()||!rejected.getMessage().contains("unsupported or conflicted status"))
                    throw new AssertionError("Unexpected rejection: "+test,rejected);
            }
        }
        System.out.println("SVN CLI FILE EXTERNAL XML / COMMIT GUARD TESTS PASSED (7 cases)");
    }
    private static SvnResult mockRead(Path project,SvnResolvedRequest request) {
        String path=request.path().toString();
        return switch(request.request().operation()) {
            case INFO -> new SvnResult.InfoResult(List.of(new SvnResult.InfoEntry(path,"file:///fixture/file","file:///fixture","fixture",1L,"file",1L,"test",null,project.toString())));
            case STATUS -> new SvnResult.StatusResult(List.of(new SvnResult.StatusEntry(path,request.path().getFileName().toString().equals("deleted.txt")?"deleted":"modified","none",false,false,false,false,"",1L)));
            default -> throw new AssertionError(request.request().operation());
        };
    }
    private static void rejectResolve(ProjectScope scope,String raw,String fragment) throws Exception {
        try {
            Path accepted=SvnToolCalls.resolve(scope,raw,true);
            throw new AssertionError("commit path was accepted: "+raw+" -> "+accepted);
        } catch(SvnToolException expected) {
            if(!expected.getMessage().contains(fragment))throw new AssertionError(expected);
        }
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
