package cn.garymb.ygomobile.bean.events;

public final class NativeGameModeChangedEvent {
	public final boolean enabled;

	public NativeGameModeChangedEvent(boolean enabled) {
		this.enabled = enabled;
	}
}
