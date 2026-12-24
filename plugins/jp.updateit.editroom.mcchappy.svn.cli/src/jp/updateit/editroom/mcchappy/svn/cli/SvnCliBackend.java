package jp.updateit.editroom.mcchappy.svn.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
        try(var commands=new Commands(executable,target,cwd,context)) {
            if(r.operation()==SvnOperation.BLAME)return blame(commands,resolved,identityInfo.entries().getFirst());
            return result(commands.run(resolved),resolved,context);
        }
    }
    private static SvnResult result(SvnCliProcess.Output output,SvnResolvedRequest resolved,SvnExecutionContext context) throws SvnToolException {
        SvnRequest r=resolved.request();
        if(r.operation()==SvnOperation.CAT) return text(output.stdout(),resolved,context);
        if(r.operation()==SvnOperation.DIFF&&!r.summarize())return new SvnResult.DiffResult(new String(output.stdout(),StandardCharsets.UTF_8));
        if(r.operation()==SvnOperation.COMMIT) {
            var matcher=java.util.regex.Pattern.compile("Committed revision ([0-9]+)\\.").matcher(new String(output.stdout(),StandardCharsets.UTF_8));
            if(!matcher.find())throw new SvnToolException("SVN commit outcome is unknown; inspect history before retrying");
            return new SvnResult.CommitResult(Long.parseLong(matcher.group(1)),resolved.paths().stream().map(Path::toString).toList());
        }
        return SvnCliXmlParser.parse(r.operation(),output.stdout());
    }
    /** blame --xml omits the text, so a second command reads it. Both must see the same revision and count lines alike. */
    private static SvnResult blame(Commands commands,SvnResolvedRequest resolved,SvnResult.InfoEntry identity) throws SvnToolException {
        SvnRequest r=resolved.request();
        boolean repository=resolved.url()!=null;
        String start=live(r.revisionStart()),end=live(r.revisionEnd()==null?(repository?"HEAD":"BASE"):r.revisionEnd()),peg=repository?live(r.repositoryPeg()):null;
        // Another commit can move HEAD between the commands, or between the ends of the range.
        if(peg!=null&&moving(peg)) {
            String pinned=pin(commands,resolved,peg,peg);
            if(peg.equals(end)) {if(peg.equals(start))start=pinned;end=pinned;}
            peg=pinned;
        }
        if(moving(end)) {
            String pinned=pin(commands,resolved,end,peg);
            if(end.equals(start))start=pinned;
            end=pinned;
        }
        Map<String,Object> range=new java.util.HashMap<>(Map.of("revisionEnd",end));
        if(start!=null)range.put("revisionStart",start);
        var blame=(SvnResult.BlameResult)SvnCliXmlParser.parse(SvnOperation.BLAME,commands.run(request("blame",resolved,range,peg)).stdout());
        byte[] content=commands.run(request("cat",resolved,Map.of("revision",end),peg)).stdout();
        // BASE, COMMITTED and PREV move when the working copy is updated or committed.
        if(List.of("BASE","COMMITTED","PREV").contains(end)) {
            SvnResult.InfoEntry current=info(commands,resolved,Map.of(),null);
            if(!java.util.Objects.equals(current.url(),identity.url())||!java.util.Objects.equals(current.lastChangedRevision(),identity.lastChangedRevision()))
                throw new SvnToolException("The working copy changed while SVN was annotating it. Retry the operation");
        }
        if(blame.lines().isEmpty())return blame; // SVN annotates nothing in content that it treats as binary.
        List<String> lines=SvnCatText.annotatedLines(content,commands.context().textCharset(commands.target()));
        if(lines==null)throw new SvnToolException("SVN cannot annotate this UTF-16 content correctly: it counts lines in the raw bytes, so its line numbers do not match the text");
        if(blame.lines().getLast().lineNumber()!=lines.size())
            throw new SvnToolException("SVN annotations do not match the file content ("+blame.lines().getLast().lineNumber()+" annotated lines, "+lines.size()+" content lines)");
        return new SvnResult.BlameResult(blame.lines().stream().filter(line->line.lineNumber()>=r.startLine()).limit(r.maxLines())
                .map(line->new SvnResult.BlameLine(line.lineNumber(),line.revision(),line.author(),lines.get(line.lineNumber()-1))).toList());
    }
    private static boolean moving(String revision) {return revision.equals("HEAD")||revision.startsWith("{");}
    private static String pin(Commands commands,SvnResolvedRequest resolved,String revision,String peg) throws SvnToolException {
        Long number=info(commands,resolved,Map.of("revision",revision),peg).revision();
        if(number==null)throw new SvnToolException("Cannot determine the SVN revision to annotate");
        return number.toString();
    }
    /** A date in the future means HEAD. SVN decides about dates near today, because its time zone can differ from the JVM's. */
    private static String live(String revision) {
        return revision!=null&&revision.startsWith("{")&&java.time.LocalDate.parse(revision.substring(1,revision.length()-1)).isAfter(java.time.LocalDate.now().plusDays(1))?"HEAD":revision;
    }
    private static SvnResult.InfoEntry info(Commands commands,SvnResolvedRequest resolved,Map<String,Object> revision,String peg) throws SvnToolException {
        var info=(SvnResult.InfoResult)SvnCliXmlParser.parse(SvnOperation.INFO,commands.run(request("info",resolved,revision,peg)).stdout());
        if(info.entries().isEmpty())throw new SvnToolException("Cannot identify the SVN target");
        return info.entries().getFirst();
    }
    private static SvnResolvedRequest request(String operation,SvnResolvedRequest source,Map<String,Object> revisions,String peg) throws SvnToolException {
        Map<String,Object> arguments=new java.util.HashMap<>(revisions);arguments.put("path",source.path().toString());
        if(source.url()!=null) {arguments.put("url",source.url());arguments.put("pegRevision",peg);}
        return new SvnResolvedRequest(SvnRequestParser.parse(operation,arguments),source.path(),List.of(),source.url());
    }
    /** Runs the commands of one operation; credentials entered for the first are reused by the rest. */
    private static final class Commands implements AutoCloseable {
        private final Path executable,target,cwd;
        private final SvnExecutionContext context;
        private SvnCredentialProvider.Credentials credentials;
        Commands(Path executable,Path target,Path cwd,SvnExecutionContext context) {this.executable=executable;this.target=target;this.cwd=cwd;this.context=context;}
        Path target() {return target;}
        SvnExecutionContext context() {return context;}
        SvnCliProcess.Output run(SvnResolvedRequest resolved) throws SvnToolException {
            SvnRequest r=resolved.request();
            if(r.operation()==SvnOperation.COMMIT)
                for(Path path:resolved.paths()) SvnCommitGuard.requireNonLinkedPath(path);
            List<String> args=SvnCliArguments.build(resolved,cwd);
            SvnCliProcess.Output output=SvnCliProcess.run(executable,args,cwd,context,credentials,certificate(executable));
            String errors=new String(output.stderr(),StandardCharsets.UTF_8);
            if(output.exitCode()!=0&&credentials==null&&r.operation().readOnly()&&(errors.contains("E170001")||errors.contains("E215004"))) {
                SvnRequest info=SvnRequestParser.parse("info",Map.of("path",target.toString()));
                var local=SvnCliProcess.run(executable,SvnCliArguments.build(new SvnResolvedRequest(info,target,List.of()),cwd),cwd,context,null,certificate(executable));
                if(local.exitCode()!=0)throw new SvnToolException("Cannot identify the SVN server for authentication");
                var details=(SvnResult.InfoResult)SvnCliXmlParser.parse(SvnOperation.INFO,local.stdout());
                String url=resolved.url()==null?details.entries().getFirst().url():resolved.url();
                java.net.URI server=java.net.URI.create(url);
                requireProtocol(server);
                credentials=context.credentials().request(server,"SVN");
                if(credentials==null)throw new SvnToolException("SVN authentication cancelled");
                output=SvnCliProcess.run(executable,args,cwd,context,credentials,certificate(executable));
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
            return output;
        }
        @Override public void close() {if(credentials!=null)credentials.close();}
    }
    private static SvnResult text(byte[] bytes,SvnResolvedRequest resolved,SvnExecutionContext context) {
        return SvnCatText.read(bytes, context.textCharset(resolved.path()), resolved.request().startLine(), resolved.request().maxLines());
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
