package cn.garymb.ygomobile.game.p2p;

/** P2P 隧道实现抛出的受检异常，message 直接展示给用户。 */
public class P2pException extends Exception {
	public P2pException(String message) {
		super(message);
	}

	public P2pException(String message, Throwable cause) {
		super(message, cause);
	}
}
