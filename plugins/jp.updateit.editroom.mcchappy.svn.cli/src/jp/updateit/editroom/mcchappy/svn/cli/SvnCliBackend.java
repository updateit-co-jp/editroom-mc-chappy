package jp.updateit.editroom.mcchappy.svn.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.osgi.framework.Bundle;
import jp.updateit.editroom.mcchappy.core.svn.*;

/** Executes the managed, packaged or user-installed (macOS/Linux) client with a closed operation vocabulary. */
public final class SvnCliBackend implements SvnManagedBackend {
    private final SvnCliRuntime runtime;
    public SvnCliBackend(Bundle bundle) {runtime=new SvnCliRuntime(bundle);}
    @Override public String id() {return "cli";}
    @Override public SvnAvailability availability() {return runtime.availability();}
    @Override public boolean downloadSupported() { return runtime.installer().supported(); }
    @Override public void install(SvnManagedBackend.Progress progress) throws Exception { runtime.installer().install(progress); }
    @Override public SvnResult execute(SvnResolvedRequest resolved,SvnExecutionContext context) throws SvnToolException {
        context.checkActive();
        SvnRequest r=resolved.request();Path target=r.operation().readOnly()?resolved.path():resolved.paths().getFirst();
        Path cwd=Files.isDirectory(target)?target:target.getParent();
        Path executable=runtime.executable();
        SvnRequest localInfo=SvnRequestParser.parse("info",Map.of("path",target.toString()));
        var identity=SvnCliProcess.run(executable,SvnCliArguments.build(new SvnResolvedRequest(localInfo,target,List.of()),cwd),cwd,context,null,certificate(executable));
        if(identity.exitCode()!=0)throw new SvnToolException("SVN target must belong to a supported working copy; no automatic upgrade is performed");
        rejectWarnings(identity);
        var identityInfo=(SvnResult.InfoResult)SvnCliXmlParser.parse(SvnOperation.INFO,identity.stdout());
        if(identityInfo.entries().isEmpty())throw new SvnToolException("Cannot identify the SVN working copy");
        requireProtocol(java.net.URI.create(identityInfo.entries().getFirst().url()));
        if (r.url() != null) resolved = new SvnResolvedRequest(r, resolved.path(), resolved.paths(),
                SvnRepositoryTarget.resolve(r.url(), identityInfo.entries().getFirst().repositoryRoot()));
        List<String> args=SvnCliArguments.build(resolved,cwd);
        SvnCliProcess.Output output=SvnCliProcess.run(executable,args,cwd,context,null,certificate(executable));
        String errors=new String(output.stderr(),StandardCharsets.UTF_8);
        if(output.exitCode()!=0 && r.operation().readOnly() && (errors.contains("E170001")||errors.contains("E215004"))) {
            SvnRequest info=SvnRequestParser.parse("info",Map.of("path",target.toString()));
            var local=SvnCliProcess.run(executable,SvnCliArguments.build(new SvnResolvedRequest(info,target,List.of()),cwd),cwd,context,null,certificate(executable));
            if(local.exitCode()!=0)throw new SvnToolException("Cannot identify the SVN server for authentication");
            var details=(SvnResult.InfoResult)SvnCliXmlParser.parse(SvnOperation.INFO,local.stdout());
            String url=resolved.url() == null ? details.entries().getFirst().url() : resolved.url();
            java.net.URI server=java.net.URI.create(url);
            requireProtocol(server);
            try(var credentials=context.credentials().request(server,"SVN")) {
                if(credentials==null)throw new SvnToolException("SVN authentication cancelled");
                output=SvnCliProcess.run(executable,args,cwd,context,credentials,certificate(executable));
            }
        }
        if(output.exitCode()!=0) {
            var code=java.util.regex.Pattern.compile("[EW][0-9]{6}").matcher(new String(output.stderr(),StandardCharsets.UTF_8));
            throw new SvnToolException((r.operation().readOnly()?"SVN operation failed":"SVN commit failed; outcome may be unknown. Verify history before retrying")+(code.find()?" ("+code.group()+")":""));
        }
        try { rejectWarnings(output); }
        catch (SvnToolException warning) {
            if (!r.operation().readOnly()) throw new SvnToolException("SVN commit returned warnings; outcome may be unknown. Verify history before retrying. " + warning.getMessage(), warning);
            throw warning;
        }
        if(r.operation()==SvnOperation.CAT) return text(output.stdout(),resolved,context);
        if(r.operation()==SvnOperation.DIFF&&!r.summarize())return new SvnResult.DiffResult(new String(output.stdout(),StandardCharsets.UTF_8));
        if(r.operation()==SvnOperation.COMMIT) {
            var matcher=java.util.regex.Pattern.compile("Committed revision ([0-9]+)\\.").matcher(new String(output.stdout(),StandardCharsets.UTF_8));
            if(!matcher.find())throw new SvnToolException("SVN commit outcome is unknown; inspect history before retrying");
            return new SvnResult.CommitResult(Long.parseLong(matcher.group(1)),resolved.paths().stream().map(Path::toString).toList());
        }
        SvnResult result=SvnCliXmlParser.parse(r.operation(),output.stdout());
        if(result instanceof SvnResult.BlameResult blame) {
            Map<String,Object> catArguments=new java.util.HashMap<>();catArguments.put("path",target.toString());
            catArguments.put("revision",r.revisionEnd()==null?(r.url()==null?"BASE":"HEAD"):r.revisionEnd());catArguments.put("maxLines",2000);
            if(resolved.url()!=null) {catArguments.put("url",resolved.url());catArguments.put("pegRevision",r.repositoryPeg());}
            SvnRequest cat=SvnRequestParser.parse("cat",catArguments);
            var content=SvnCliProcess.run(executable,SvnCliArguments.build(new SvnResolvedRequest(cat,target,List.of(),resolved.url()),cwd),cwd,context,null,certificate(executable));
            if(content.exitCode()!=0)throw new SvnToolException("Cannot read annotated SVN content");
            rejectWarnings(content);
            String[] lines=new String(content.stdout(),context.textCharset(target)).split("\\R",-1);
            List<SvnResult.BlameLine> out=new ArrayList<>();
            for(var line:blame.lines())if(line.lineNumber()>=r.startLine()&&out.size()<r.maxLines())out.add(new SvnResult.BlameLine(line.lineNumber(),line.revision(),line.author(),line.lineNumber()<=lines.length?lines[line.lineNumber()-1]:""));
            return new SvnResult.BlameResult(List.copyOf(out));
        }
        return result;
    }
    private static SvnResult text(byte[] bytes,SvnResolvedRequest resolved,SvnExecutionContext context) {
        for(byte b:bytes)if(b==0)return new SvnResult.TextResult("",true);
        String[] lines=new String(bytes,context.textCharset(resolved.path())).split("\\R",-1);
        int start=Math.min(lines.length,resolved.request().startLine()-1),end=Math.min(lines.length,start+resolved.request().maxLines());
        return new SvnResult.TextResult(String.join("\n",java.util.Arrays.copyOfRange(lines,start,end)),false);
    }
    /** Only the managed/packaged runtime ships its own CA bundle; a user-installed client keeps its system trust store. */
    private static Path certificate(Path executable) {
        if(SvnSystemExecutable.candidates(org.eclipse.core.runtime.Platform.getOS()).contains(executable))return null;
        Path p=executable.getParent().getParent().resolve("ssl/cacert.pem");return Files.isRegularFile(p)?p:null;}
    private static void rejectWarnings(SvnCliProcess.Output output) throws SvnToolException {
        String errors = new String(output.stderr(), StandardCharsets.UTF_8);
        var codes = java.util.regex.Pattern.compile("\\bW[0-9]{6}\\b").matcher(errors);
        java.util.Set<String> warnings = new java.util.LinkedHashSet<>();
        while (codes.find() && warnings.size() < 8) warnings.add(codes.group());
        if (!warnings.isEmpty() || errors.contains("svn: warning:"))
            throw new SvnToolException("SVN returned warnings; the result may be incomplete"
                    + (warnings.isEmpty() ? "" : " (" + String.join(", ", warnings) + ")")
                    + ". Check the target path and revision range.");
    }
    private static void requireProtocol(java.net.URI server) throws SvnToolException {
        if(!List.of("http","https","svn","file").contains(server.getScheme()))throw new SvnToolException("Use the editroom-subclipse / Subclipse backend for this SVN protocol");
    }
}
