package jp.updateit.editroom.mcchappy.core.svn;

public interface SvnBackend {
    String SERVICE_PROPERTY = "codex.svn.backend";
    String id();
    SvnAvailability availability();
    SvnResult execute(SvnResolvedRequest request, SvnExecutionContext context) throws SvnToolException;
}
