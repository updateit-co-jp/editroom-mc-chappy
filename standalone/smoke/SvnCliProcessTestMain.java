package jp.updateit.editroom.mcchappy.core.svn;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Uses a development-only client against a throwaway file:// repository. */
public final class SvnCliProcessTestMain {
    private SvnCliProcessTestMain() { }
    public static void main(String[] args) throws Exception {
        Path executable=Path.of(args[0]).toAbsolutePath(),wc=Path.of(args[1]).toAbsolutePath(),file=wc.resolve("日本語 a@b.txt");
        byte[] before=Files.readAllBytes(file);
        AtomicBoolean cancelled=new AtomicBoolean();
        SvnExecutionContext context=new SvnExecutionContext(cancelled::get,Instant.now().plusSeconds(30),(u,r)->{throw new SvnToolException("Unexpected authentication");},p->StandardCharsets.UTF_8);
        for(SvnOperation op:SvnOperation.values()) {
            if(!op.readOnly())continue;
            Path target=op==SvnOperation.LIST?wc:file;
            Map<String,Object> arguments=op==SvnOperation.PROPGET?Map.of("path",target.toString(),"name","test:property"):Map.of("path",target.toString());
            SvnRequest request=SvnRequestParser.parse(op.toolName(),arguments);
            var output=SvnCliProcess.run(executable,SvnCliArguments.build(new SvnResolvedRequest(request,target,List.of()),wc),wc,context,null,null);
            if(output.exitCode()!=0)throw new AssertionError(op+": "+new String(output.stderr(),StandardCharsets.UTF_8));
            if(op==SvnOperation.CAT) {
                require(new String(output.stdout(),StandardCharsets.UTF_8).equals("first line\nsecond line\n"),"BASE contents");
            } else if(op==SvnOperation.DIFF) {
                String diff=new String(output.stdout(),StandardCharsets.UTF_8);require(diff.contains("-second line")&&diff.contains("+changed line"),"working diff");
            } else {
                SvnResult parsed=SvnCliXmlParser.parse(op,output.stdout());
                require(!SvnResultFormatter.format(parsed).isBlank(),"nonempty "+op);
            }
        }
        require(java.util.Arrays.equals(before,Files.readAllBytes(file)),"read operations changed content");
        cancelled.set(true);
        try {SvnCliProcess.run(executable,List.of("--version"),wc,context,null,null);throw new AssertionError("cancelled process launched");}
        catch(SvnToolException expected) { }
        var expired=new SvnExecutionContext(()->false,Instant.now().minusSeconds(1),null,p->StandardCharsets.UTF_8);
        try {SvnCliProcess.run(executable,List.of("--version"),wc,expired,null,null);throw new AssertionError("expired process launched");}
        catch(SvnToolException expected) { }
        System.out.println("REAL SVN: NINE READ OPERATIONS / LITERAL PATHS / CANCELLATION PASSED");
    }
    private static void require(boolean condition,String message) {if(!condition)throw new AssertionError(message);}
}
