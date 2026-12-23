package jp.updateit.editroom.mcchappy.core.svn;

/** Optional runtime management, invoked only by explicit Preferences actions. */
public interface SvnManagedBackend extends SvnBackend {
    boolean downloadSupported();
    void install(Progress progress) throws Exception;
    interface Progress {
        void update(String message, long completed, long total);
        boolean cancelled();
    }
}
