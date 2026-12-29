package com.fongmi.android.tv.node;

/**
 * A local Node.js project managed by {@link LocalNodeServiceManager}.
 *
 * <p>Configuration fields are persisted as JSON; the runtime fields
 * ({@code state}, {@code port}, {@code error}) are transient and rebuilt while
 * the service manager is running.</p>
 */
public final class LocalNodeProject {
    public enum State { STOPPED, STARTING, RUNNING, STOPPING, FAILED }

    private String id = "";
    private String name = "";
    private String entry = "";
    private String sourceUrl = "";
    /** GitHub repository used by the manual update action, e.g. https://github.com/owner/repo. */
    private String updateUrl = "";
    private boolean autoStart;
    private long createdAt;

    private transient volatile State state = State.STOPPED;
    private transient volatile int port;
    private transient volatile String error = "";

    public LocalNodeProject() {
    }

    public LocalNodeProject(String id, String name, String entry, String sourceUrl) {
        this.id = id == null ? "" : id;
        this.name = name == null ? "" : name;
        this.entry = entry == null ? "" : entry;
        this.sourceUrl = sourceUrl == null ? "" : sourceUrl;
        this.createdAt = System.currentTimeMillis();
    }

    public String getId() { return id == null ? "" : id; }
    public void setId(String id) { this.id = id == null ? "" : id; }

    public String getName() { return name == null || name.trim().isEmpty() ? getId() : name; }
    public String getRawName() { return name == null ? "" : name; }
    public void setName(String name) { this.name = name == null ? "" : name; }

    public String getEntry() { return entry == null ? "" : entry; }
    public void setEntry(String entry) { this.entry = entry == null ? "" : entry; }

    public String getSourceUrl() { return sourceUrl == null ? "" : sourceUrl; }
    public void setSourceUrl(String sourceUrl) { this.sourceUrl = sourceUrl == null ? "" : sourceUrl; }

    public String getUpdateUrl() { return updateUrl == null ? "" : updateUrl; }
    public void setUpdateUrl(String updateUrl) { this.updateUrl = updateUrl == null ? "" : updateUrl; }

    /** Whether the project can be updated from a remote source. */
    public boolean hasUpdateSource() { return !getUpdateUrl().trim().isEmpty(); }

    public boolean isAutoStart() { return autoStart; }
    public void setAutoStart(boolean autoStart) { this.autoStart = autoStart; }

    public long getCreatedAt() { return createdAt; }
    public void setCreatedAt(long createdAt) { this.createdAt = createdAt; }

    public State getState() { return state == null ? State.STOPPED : state; }
    public void setState(State state) { this.state = state == null ? State.STOPPED : state; }

    public int getPort() { return port; }
    public void setPort(int port) { this.port = port; }

    public String getError() { return error == null ? "" : error; }
    public void setError(String error) { this.error = error == null ? "" : error; }

    public boolean isRunning() { return getState() == State.RUNNING; }

    public boolean sameId(String other) { return other != null && getId().equals(other); }
}
