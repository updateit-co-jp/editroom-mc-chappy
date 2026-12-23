package jp.updateit.editroom.mcchappy.svn.cli;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;
import jp.updateit.editroom.mcchappy.core.MiniJson;
import jp.updateit.editroom.mcchappy.core.JsonValues;
import jp.updateit.editroom.mcchappy.core.svn.*;

/**
 * Resolves the SVN client: the hash-verified managed download (Windows), a packaged runtime, or on
 * macOS/Linux a user-installed client at a fixed package-manager location. Never searches the host PATH.
 */
final class SvnCliRuntime {
    private final Bundle bundle;
    private Path executable;
    SvnCliRuntime(Bundle bundle) {this.bundle=bundle;}
    SvnCliInstaller installer() {
        return new SvnCliInstaller(Platform.getStateLocation(bundle).toFile().toPath().resolve("managed-svn"), Platform.getOS(), Platform.getOSArch());
    }
    private String prefix() {return "native/"+Platform.getOS()+"-"+Platform.getOSArch()+"/";}
    SvnAvailability availability() {
        try {
            Path candidate = executable();
            String version = probe(candidate);
            if (version == null)
                return new SvnAvailability(false, "", "SVN executable could not start: " + candidate
                        + (Platform.OS_WIN32.equals(Platform.getOS()) ? ". Check the runtime and its required DLLs." : ""));
            return new SvnAvailability(true, version, (systemInstalled(candidate) ? "User-installed: " : "") + candidate);
        } catch (Exception e) {
            return new SvnAvailability(false, "", e.getMessage());
        }
    }
    /** Runs {@code --version --quiet} without a shell; returns the version or null when it cannot start. */
    private static String probe(Path candidate) throws SvnToolException {
        var context = new SvnExecutionContext(() -> false, java.time.Instant.now().plusSeconds(10),
                (server, realm) -> null, path -> java.nio.charset.StandardCharsets.UTF_8);
        var result = SvnCliProcess.run(candidate, List.of("--version", "--quiet"), candidate.getParent(), context, null, null);
        String version = new String(result.stdout(), java.nio.charset.StandardCharsets.UTF_8).strip();
        return result.exitCode() == 0 && version.matches("[0-9]+\\.[0-9]+\\.[0-9]+.*") ? version : null;
    }
    private boolean systemInstalled(Path candidate) {
        return SvnSystemExecutable.candidates(Platform.getOS()).contains(candidate);
    }
    /** macOS/Linux: a user-installed client at a fixed package-manager location. Re-detected when it disappears. */
    private Path systemExecutable() throws SvnToolException {
        String os = Platform.getOS();
        if (executable != null && systemInstalled(executable) && Files.isRegularFile(executable)) return executable;
        executable = null;
        var candidates = SvnSystemExecutable.candidates(os);
        var detected = SvnSystemExecutable.detect(candidates, SvnCliRuntime::probe);
        if (detected == null) throw new SvnToolException(SvnSystemExecutable.notFoundMessage(os, candidates));
        executable = detected.executable();
        return executable;
    }
    synchronized Path executable() throws SvnToolException {
        try {
            Path managed = installer().executable();
            if (managed != null) return managed;
            if(executable!=null&&!systemInstalled(executable))return executable;
            var manifestUrl=bundle.getResource(prefix()+"manifest.json");
            if(manifestUrl==null) {
                if(SvnSystemExecutable.applies(Platform.getOS()))return systemExecutable();
                throw new SvnToolException(installer().supported()
                    ? "SVN CLI is not installed. Use Download / Install in Preferences > MC-Chappy > SVN."
                    : "Automatic SVN CLI installation is not supported for " + Platform.getOS()+"/"+Platform.getOSArch()+". Use editroom-subclipse / Subclipse or see the Apache binary packages page.");
            }
            Map<String,Object> manifest;
            try(var in=manifestUrl.openStream()) {manifest=MiniJson.parseObject(new String(in.readNBytes(1024*1024),java.nio.charset.StandardCharsets.UTF_8));}
            String version=JsonValues.string(manifest.get("version"));
            if(version==null||!version.matches("[A-Za-z0-9._-]+")||version.equals(".")||version.equals(".."))throw new SvnToolException("Invalid SVN runtime version");
            Path root=Platform.getStateLocation(bundle).toFile().toPath().resolve("svn-cli").resolve(version).resolve(Platform.getOS()+"-"+Platform.getOSArch());
            Files.createDirectories(root);
            List<Object> files=JsonValues.array(manifest.get("files"));
            if(files.isEmpty())throw new SvnToolException("Empty SVN runtime manifest");
            for(Object row:files) {
                Map<String,Object> entry=JsonValues.object(row);String name=JsonValues.string(entry.get("path")),hash=JsonValues.string(entry.get("sha256"));
                if(name==null||name.contains("\\")||name.contains(":")||name.startsWith("/")||hash==null||!hash.matches("[a-f0-9]{64}"))throw new SvnToolException("Invalid SVN runtime file manifest");
                Path output=root.resolve(name).normalize();if(!output.startsWith(root)||output.equals(root))throw new SvnToolException("Unsafe SVN runtime path");
                Path check=output;while(check!=null&&check.startsWith(root)) {if(Files.isSymbolicLink(check))throw new SvnToolException("SVN runtime contains a symbolic link");check=check.getParent();}
                if(!Files.isRegularFile(output)||!digest(Files.readAllBytes(output)).equals(hash)) {
                    var url=bundle.getResource(prefix()+name);if(url==null)throw new SvnToolException("SVN runtime resource is missing");
                    byte[] bytes;try(var in=url.openStream()) {bytes=in.readNBytes(128*1024*1024);}
                    if(!digest(bytes).equals(hash))throw new SvnToolException("SVN runtime checksum mismatch");
                    Files.createDirectories(output.getParent());Path temp=Files.createTempFile(output.getParent(),"svn-",".tmp");
                    try {Files.write(temp,bytes);Files.move(temp,output,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}finally {Files.deleteIfExists(temp);}
                }
                if(Boolean.TRUE.equals(entry.get("executable"))&&!Platform.OS_WIN32.equals(Platform.getOS()))Files.setPosixFilePermissions(output,java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
            }
            Path candidate=root.resolve(Platform.OS_WIN32.equals(Platform.getOS())?"bin/svn.exe":"bin/svn");
            if(!Files.isRegularFile(candidate))throw new SvnToolException("SVN executable not listed in runtime");
            // Require the executable itself to be covered by the manifest.
            String exeName=Platform.OS_WIN32.equals(Platform.getOS())?"bin/svn.exe":"bin/svn";
            if(files.stream().noneMatch(f->exeName.equals(JsonValues.string(JsonValues.object(f).get("path")))))throw new SvnToolException("SVN executable is not checksum-protected");
            executable=candidate;return executable;
        } catch(SvnToolException e) {throw e;}
        catch(Exception e) {throw new SvnToolException("Cannot extract the bundled SVN runtime",e);}
    }
    private static String digest(byte[] bytes) throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
}
