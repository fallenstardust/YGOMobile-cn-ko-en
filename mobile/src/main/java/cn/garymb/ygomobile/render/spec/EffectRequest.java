package cn.garymb.ygomobile.render.spec;

/**
 * 一次画布特效播放请求（参数与 SpecEffectView.startCard 对应）。
 * 视觉播放与消息闸门分离：blockFrames 对齐 C++ WaitFrameSignal 的消息阻塞帧数，
 * 大图视觉按 visualCapFrames / delayFrames 独立播控，新请求覆盖旧画布状态而不串行排队。
 */
final class EffectRequest {
    final int type, code, param;
    final float blockFrames, visualCapFrames, delayFrames, difInit;
    final String text, subText;

    EffectRequest(int type, int code, int param, float blockFrames, float visualCapFrames,
                  float delayFrames, String text, String subText, float difInit) {
        this.type = type;
        this.code = code;
        this.param = param;
        this.blockFrames = blockFrames;
        this.visualCapFrames = visualCapFrames;
        this.delayFrames = delayFrames;
        this.text = text;
        this.subText = subText;
        this.difInit = difInit;
    }
}
