package jp.updateit.editroom.mcchappy.core.svn;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Exercises the input trust boundary without an Eclipse runtime. */
public final class SvnRequestParserTestMain {
    private SvnRequestParserTestMain() { }
    public static void main(String[] args) throws Exception {
        String sample = "先頭\r\n日本ABC\n最後";
        for (var charset : List.of(java.nio.charset.StandardCharsets.UTF_16LE, java.nio.charset.StandardCharsets.UTF_16BE)) {
            byte[] data = sample.getBytes(charset), withBom = new byte[data.length+2];
            boolean le = charset.equals(java.nio.charset.StandardCharsets.UTF_16LE);
            withBom[0]=(byte)(le?255:254); withBom[1]=(byte)(le?254:255); System.arraycopy(data,0,withBom,2,data.length);
            if (!SvnCatText.read(withBom,java.nio.charset.StandardCharsets.UTF_8,2,1).equals(new SvnResult.TextResult("日本ABC",false))
                    || !SvnCatText.read(data,charset,2,1).text().equals("日本ABC")) throw new AssertionError("UTF-16 range or byte order");
        }
        for(byte[] invalid:List.of(new byte[]{-1,-2,65},new byte[]{-2,-1,(byte)0xd8,0},new byte[]{0,1,-1}))
            if(!SvnCatText.read(invalid,java.nio.charset.StandardCharsets.UTF_8,1,3).binary()) throw new AssertionError("Malformed or binary SVN content");
        if(!SvnCatText.read(sample.getBytes(java.nio.charset.StandardCharsets.UTF_8),java.nio.charset.StandardCharsets.UTF_8,2,1).text().equals("日本ABC"))
            throw new AssertionError("UTF-8 range");

        // The configured charset may be only a default. Text without NUL bytes must not be hidden as binary.
        byte[] legacy="// 日本語\nint x=1;\n\u001a".getBytes(java.nio.charset.Charset.forName("windows-31j"));
        if(!SvnCatText.read(legacy,java.nio.charset.StandardCharsets.UTF_8,2,1).equals(new SvnResult.TextResult("int x=1;",false)))
            throw new AssertionError("legacy text in a UTF-8 workspace");
        if(!SvnCatText.read("k=名\nx=1".getBytes(java.nio.charset.StandardCharsets.UTF_8),java.nio.charset.StandardCharsets.ISO_8859_1,2,1).text().equals("x=1"))
            throw new AssertionError("UTF-8 text with a single-byte default charset");

        for (SvnOperation op : SvnOperation.values()) {
            Map<String,Object> input = op == SvnOperation.COMMIT ? Map.of("paths",List.of("project/a.txt"),"message","test")
                    : op == SvnOperation.PROPGET ? Map.of("path","project/a.txt","name","svn:mime-type") : Map.of("path","project/a.txt");
            SvnRequest parsed = SvnRequestParser.parse(op.toolName(), input);
            require(parsed.operation() == op, "operation");
            List<String> cli = SvnCliArguments.build(new SvnResolvedRequest(parsed,Path.of("/ws/project/a.txt"),List.of(Path.of("/ws/project/a.txt"))),Path.of("/ws"));
            require(cli.get(0).equals("--non-interactive"),"noninteractive");
            require(cli.contains("--") && cli.getLast().equals(op == SvnOperation.DIFF ? "project/a.txt" : "project/a.txt@"),"literal path");
            if (op == SvnOperation.DIFF) require(cli.contains("--internal-diff"),"internal diff");
        }
        for (String op : List.of("update","cleanup","add","propset","svn log")) reject(op,Map.of("path","a"));
        for (String key : List.of("args","command","options")) reject("log",Map.of("path","a",key,"--help"));
        for (String rev : List.of("1;rm","-1","HEAD:1","{2026-02-30}")) reject("cat",Map.of("path","a","revision",rev));
        for (String path : List.of("https://server/a","file:/repo","^/a","-r","a\u0000b","a".repeat(4097))) {
            reject("log",Map.of("path",path));
            reject("commit",Map.of("paths",List.of(path),"message","test"));
        }
        reject("diff",Map.of("path","a","change",1,"revisionFrom","1","revisionTo","2"));
        reject("diff",Map.of("path","a","revisionFrom","1"));
        reject("diff",Map.of("path","a","summarize",true));
        reject("diff",Map.of("path","a","url","^/trunk"));
        reject("status",Map.of("path","a","url","^/trunk"));
        reject("commit",Map.of("paths",List.of("a"),"message","test","url","^/trunk"));
        reject("cat",Map.of("path","a","pegRevision","3"));
        reject("cat",Map.of("path","a","url","^/trunk","revision","BASE"));
        reject("cat",Map.of("path","a","url","^/trunk","pegRevision","{2026-02-30}"));
        for (String url : List.of("https://user:secret@host/repo", "https://host/repo?x=1", "https://host/repo#part", "ssh://host/repo",
                "^/../other", "^/%2e%2e/other", "^/trunk%2f..%2fother", "^/trunk\\other", "^/trunk/%00", "^//other"))
            reject("log",Map.of("path","a","url",url));
        require(SvnRepositoryTarget.resolve("^/trunk/file%20a@b.txt", "https://host/repo").equals("https://host/repo/trunk/file%20a@b.txt"), "repository relative target");
        require(SvnRepositoryTarget.resolve("https://HOST:443/repo/trunk", "https://host/repo").contains("/repo/trunk"), "same origin default port");
        for (String url : List.of("https://other/repo/trunk", "https://host/repo-evil/trunk", "https://host/other/trunk", "http://host/repo/trunk")) {
            try { SvnRepositoryTarget.resolve(url, "https://host/repo"); throw new AssertionError("allowed unrelated repository"); }
            catch (SvnToolException expected) { }
        }
        var remote = SvnRequestParser.parse("diff", Map.of("path","a","url","^/","change",3,"summarize",true));
        String resolvedUrl = SvnRepositoryTarget.resolve(remote.url(), "https://host/repo");
        var remoteArguments = SvnCliArguments.build(new SvnResolvedRequest(remote,Path.of("/ws/a"),List.of(),resolvedUrl),Path.of("/ws"));
        require(remoteArguments.getLast().equals("https://host/repo/@3") && !remoteArguments.contains("--internal-diff"), "remote summary literal URL and compatible flags");
        try { SvnCliArguments.build(new SvnResolvedRequest(remote,Path.of("/ws/a"),List.of()),Path.of("/ws")); throw new AssertionError("unapproved URL target used"); }
        catch (IllegalArgumentException expected) { }
        for (Object n : List.of("1",0,201,1.5,Double.NaN)) reject("log",Map.of("path","a","limit",n));
        reject("commit",Map.of("paths",List.of(),"message","test"));
        reject("commit",Map.of("paths",List.of("a"),"message"," "));
        SvnRequest weird = SvnRequestParser.parse("cat",Map.of("path","日本語 a@b.txt"));
        require(SvnCliArguments.build(new SvnResolvedRequest(weird,Path.of("/ws/日本語 a@b.txt"),List.of()),Path.of("/ws")).getLast().equals("日本語 a@b.txt@"),"unicode literal");
        String longText = "a".repeat(23999) + "😀" + "a".repeat(100);
        String limited = SvnOutputLimiter.limit(longText);
        require(limited.length() <= 24000 && limited.contains("truncated"),"bounded output");
        for (int i=0;i<limited.length();i++) if (Character.isHighSurrogate(limited.charAt(i))) require(i+1<limited.length() && Character.isLowSurrogate(limited.charAt(++i)),"surrogate");
        require(SvnOutputLimiter.limit("x".repeat(24000)).length()==24000,"exact boundary");
        try (var credentials = new SvnCredentialProvider.Credentials("user","secret".toCharArray())) {
            require(!credentials.toString().contains("secret"),"no credential logging");
            char[] copy = credentials.password(); copy[0]='!'; require(credentials.password()[0]=='s',"defensive password copy");
        }
        var log = (SvnResult.LogResult) SvnCliXmlParser.parse(SvnOperation.LOG,
                "<log><logentry revision='12'><author>user</author><date>2026-11-13T00:00:00Z</date><msg>text</msg></logentry></log>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        require(log.entries().size() == 1 && log.entries().getFirst().revision() == 12, "XML log data");
        require(SvnResultFormatter.format(log).contains("r12 | user | 2026-11-13T00:00:00Z"), "stable formatting");
        var emptyLog = (SvnResult.LogResult) SvnCliXmlParser.parse(SvnOperation.LOG, "<log/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var logRequest = SvnRequestParser.parse("log", Map.of("path", "project/a.txt", "revisionStart", "0", "revisionEnd", "0"));
        String emptyLogText = SvnResultFormatter.format(emptyLog, new SvnResolvedRequest(logRequest, Path.of("/ws/project/a.txt"), List.of()), "cli");
        require(emptyLogText.contains("0 entries") && emptyLogText.contains("Revision range: 0:0")
                && emptyLogText.contains("Target: /ws/project/a.txt") && emptyLogText.contains("backend=cli"), "diagnosable empty log");
        var diffRequest = SvnRequestParser.parse("diff", Map.of("path", "project/a.txt"));
        String emptyDiffText = SvnResultFormatter.format(new SvnResult.DiffResult(""), new SvnResolvedRequest(diffRequest, Path.of("/ws/project/a.txt"), List.of()), "cli");
        require(emptyDiffText.contains("No differences found") && emptyDiffText.contains("BASE -> WORKING (saved files on disk)"), "diagnosable clean diff");
        require(SvnResultFormatter.format(new SvnResult.DiffResult("x".repeat(30000)), new SvnResolvedRequest(diffRequest, Path.of("/ws/project/a.txt"), List.of()), "cli").length() <= 24000,
                "request context must fit within the output limit");
        require(SvnResultFormatter.format(new SvnResult.StatusResult(List.of())).contains("0 entries"), "clean status explanation");
        require(SvnResultFormatter.format(new SvnResult.TextResult("", false)).contains("No text returned"), "empty text explanation");
        for (SvnOperation op : List.of(SvnOperation.LOG, SvnOperation.INFO, SvnOperation.STATUS, SvnOperation.LIST,
                SvnOperation.BLAME, SvnOperation.PROPGET, SvnOperation.PROPLIST, SvnOperation.DIFF)) {
            try { SvnCliXmlParser.parse(op, "<unexpected/>".getBytes(java.nio.charset.StandardCharsets.UTF_8)); throw new AssertionError("accepted wrong XML document: " + op); }
            catch (SvnToolException expected) { require(expected.getMessage().contains("Unexpected SVN XML root"), "root rejection reason"); }
        }
        try { SvnCliXmlParser.parse(SvnOperation.INFO, "<info/>".getBytes(java.nio.charset.StandardCharsets.UTF_8)); throw new AssertionError("accepted missing metadata"); }
        catch (SvnToolException expected) { }
        try {
            SvnCliXmlParser.parse(SvnOperation.LOG, "<!DOCTYPE log [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><log>&x;</log>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            throw new AssertionError("accepted external entity");
        } catch (SvnToolException expected) { }
        System.out.println("SVN REQUEST / ARGUMENT / OUTPUT SECURITY TESTS PASSED");
    }
    private static void reject(String op,Map<String,Object> input) throws Exception {
        try { SvnRequestParser.parse(op,input); throw new AssertionError("accepted " + op + " " + input); }
        catch (SvnToolException expected) { }
    }
    private static void require(boolean condition,String label) { if (!condition) throw new AssertionError(label); }
}
