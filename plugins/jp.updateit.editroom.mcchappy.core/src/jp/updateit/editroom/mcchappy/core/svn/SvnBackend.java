package jp.updateit.editroom.mcchappy.core.svn;

public interface SvnBackend {
    String SERVICE_PROPERTY = "codex.svn.backend";
    String id();
    SvnAvailability availability();
    SvnResult execute(SvnResolvedRequest request, SvnExecutionContext context) throws SvnToolException;

    /** Bind the label to the operation, without looking up a service again after a write. */
    default Execution executeWithLabel(SvnResolvedRequest request, SvnExecutionContext context) throws SvnToolException {
        String label = id();
        return new Execution(execute(request, context), label);
    }

    record Execution(SvnResult result, String label) { }
}
