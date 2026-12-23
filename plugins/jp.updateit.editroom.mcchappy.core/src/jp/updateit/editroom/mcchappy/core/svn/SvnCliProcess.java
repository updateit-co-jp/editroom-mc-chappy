package jp.updateit.editroom.mcchappy.core.svn;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Bounded shell-free subprocess transport. The caller supplies a verified managed or fixed-location executable. */
public final class SvnCliProcess {
    private SvnCliProcess() { }
    public record Output(byte[] stdout, byte[] stderr, int exitCode) { }
    public static Output run(Path executable,List<String> args,Path cwd,SvnExecutionContext context,
            SvnCredentialProvider.Credentials credentials,Path certificates) throws SvnToolException {
        if(!executable.isAbsolute()||!Files.isRegularFile(executable))throw new SvnToolException("SVN executable is missing: "+executable);
        context.checkActive();
        List<String> cmd=new ArrayList<>();cmd.add(executable.toString());cmd.addAll(args);
        if(credentials!=null) {cmd.add(1,"--username");cmd.add(2,credentials.username());cmd.add(3,"--password-from-stdin");cmd.add(4,"--no-auth-cache");}
        Process process=null;
        var readers=Executors.newVirtualThreadPerTaskExecutor();
        try {
            ProcessBuilder builder=new ProcessBuilder(cmd).directory(cwd.toFile());
            var env=builder.environment();env.keySet().removeIf(k->k.toUpperCase(java.util.Locale.ROOT).startsWith("SVN_"));
            env.remove("EDITOR");env.remove("VISUAL");
            String os=System.getProperty("os.name","").toLowerCase(java.util.Locale.ROOT);
            if(!os.contains("win"))env.put("LC_ALL",os.contains("mac")?"en_US.UTF-8":"C.UTF-8");
            if(certificates!=null)env.put("SSL_CERT_FILE",certificates.toString());
            process=builder.start(); final Process child=process;
            var stdout=readers.submit(()->read(child.getInputStream(),child));
            var stderr=readers.submit(()->read(child.getErrorStream(),child));
            try(var stdin=child.getOutputStream()) {
                if(credentials!=null) {
                    char[] secret=credentials.password();
                    try { var writer=new java.io.OutputStreamWriter(stdin,StandardCharsets.UTF_8);writer.write(secret);writer.write('\n');writer.flush(); }
                    finally {java.util.Arrays.fill(secret,'\0');}
                }
            }
            while(!child.waitFor(100,TimeUnit.MILLISECONDS))context.checkActive();
            context.checkActive();
            return new Output(stdout.get(Math.max(1,java.time.Duration.between(java.time.Instant.now(),context.deadline()).toMillis()),TimeUnit.MILLISECONDS),
                    stderr.get(Math.max(1,java.time.Duration.between(java.time.Instant.now(),context.deadline()).toMillis()),TimeUnit.MILLISECONDS),child.exitValue());
        } catch(SvnToolException e) {throw e;}
        catch(InterruptedException e) {Thread.currentThread().interrupt();throw new SvnToolException("SVN operation cancelled",e);}
        catch(Exception e) {throw new SvnToolException("SVN process failed",e);}
        finally {if(process!=null) {
                try {process.descendants().forEach(ProcessHandle::destroyForcibly);}
                catch(RuntimeException restrictedHost) { /* Always terminate the known child even if host enumeration is unavailable. */ }
                finally {process.destroyForcibly();}
            }
            readers.shutdownNow();
        }
    }
    private static byte[] read(InputStream stream,Process child) throws java.io.IOException {
        try(stream;var out=new ByteArrayOutputStream()) {
            byte[] buffer=new byte[8192];int count;
            while((count=stream.read(buffer))!=-1) {
                if(out.size()+count>SvnOutputLimiter.MAX_RAW_BYTES) {child.destroyForcibly();throw new java.io.IOException("SVN output exceeds the input limit");}
                out.write(buffer,0,count);
            }
            return out.toByteArray();
        }
    }
}
