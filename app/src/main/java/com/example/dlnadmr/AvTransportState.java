package com.example.dlnadmr;

/** AVTransport 状态机：维护当前 URI 与播放状态，响应控制点查询。 */
public class AvTransportState {

    public enum State { NO_MEDIA_PRESENT, STOPPED, PLAYING, PAUSED_PLAYBACK, TRANSITIONING }

    private volatile State state = State.NO_MEDIA_PRESENT;
    private volatile String currentUri = "";
    private volatile String currentUriMetaData = "";
    private volatile long positionSeconds = 0;

    public synchronized void setUri(String uri, String meta) {
        this.currentUri = uri == null ? "" : uri;
        this.currentUriMetaData = meta == null ? "" : meta;
        this.positionSeconds = 0;
        this.state = this.currentUri.isEmpty() ? State.NO_MEDIA_PRESENT : State.STOPPED;
    }

    public synchronized void play() {
        if (!currentUri.isEmpty()) state = State.PLAYING;
    }

    public synchronized void pause() {
        if (state == State.PLAYING) state = State.PAUSED_PLAYBACK;
    }

    public synchronized void stop() {
        state = State.STOPPED;
        positionSeconds = 0;
    }

    public synchronized void seek(long sec) {
        positionSeconds = Math.max(0, sec);
    }

    public synchronized String getStateName() { return state.name(); }
    public synchronized String getUri() { return currentUri; }
    public synchronized String getUriMetaData() { return currentUriMetaData; }
    public synchronized long getPositionSeconds() { return positionSeconds; }
}