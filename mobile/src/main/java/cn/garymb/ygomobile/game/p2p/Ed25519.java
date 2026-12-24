package cn.garymb.ygomobile.game.p2p;

import java.math.BigInteger;
import java.security.MessageDigest;

/** 纯 Java 的 Ed25519 签名实现（仅用于 relay 端点身份认证）。 */
final class Ed25519 {
	private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
	private static final BigInteger L = BigInteger.ONE.shiftLeft(252)
			.add(new BigInteger("27742317777372353535851937790883648493"));
	private static final BigInteger D = BigInteger.valueOf(-121665)
			.multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P);
	private static final BigInteger D2 = D.shiftLeft(1).mod(P);

	private static final BigInteger BX = new BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202");
	private static final BigInteger BY = new BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960");
	private static final BigInteger[] BASE = {BX, BY, BigInteger.ONE, BX.multiply(BY).mod(P)};
	private static final BigInteger[] IDENTITY = {BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO};

	private Ed25519() {}

	static byte[] publicKey(byte[] seed) {
		return encodePoint(scalarMult(clampedScalar(seed), BASE));
	}

	static byte[] sign(byte[] seed, byte[] publicKey, byte[] message) {
		try {
			byte[] h = MessageDigest.getInstance("SHA-512").digest(seed);
			byte[] aBytes = new byte[32];
			System.arraycopy(h, 0, aBytes, 0, 32);
			clamp(aBytes);
			BigInteger a = new BigInteger(1, reverse(aBytes));
			byte[] prefix = new byte[32];
			System.arraycopy(h, 32, prefix, 0, 32);

			MessageDigest md = MessageDigest.getInstance("SHA-512");
			md.update(prefix);
			md.update(message);
			BigInteger r = new BigInteger(1, reverse(md.digest())).mod(L);
			byte[] rEnc = encodePoint(scalarMult(r, BASE));

			md.reset();
			md.update(rEnc);
			md.update(publicKey);
			md.update(message);
			BigInteger k = new BigInteger(1, reverse(md.digest())).mod(L);
			BigInteger s = r.add(k.multiply(a)).mod(L);

			byte[] sig = new byte[64];
			System.arraycopy(rEnc, 0, sig, 0, 32);
			System.arraycopy(toLittleEndian32(s), 0, sig, 32, 32);
			return sig;
		} catch (Exception e) {
			throw new IllegalStateException("Ed25519 sign failed", e);
		}
	}

	private static BigInteger clampedScalar(byte[] seed) {
		try {
			byte[] h = MessageDigest.getInstance("SHA-512").digest(seed);
			byte[] aBytes = new byte[32];
			System.arraycopy(h, 0, aBytes, 0, 32);
			clamp(aBytes);
			return new BigInteger(1, reverse(aBytes));
		} catch (Exception e) {
			throw new IllegalStateException("Ed25519 key derivation failed", e);
		}
	}

	private static void clamp(byte[] a) {
		a[0] &= (byte) 248;
		a[31] &= (byte) 127;
		a[31] |= (byte) 64;
	}

	private static byte[] toLittleEndian32(BigInteger value) {
		byte[] be = value.toByteArray();
		byte[] out = new byte[32];
		for (int i = 0; i < 32 && i < be.length; i++) {
			out[i] = be[be.length - 1 - i];
		}
		return out;
	}

	private static byte[] reverse(byte[] in) {
		byte[] out = new byte[in.length];
		for (int i = 0; i < in.length; i++) out[i] = in[in.length - 1 - i];
		return out;
	}

	private static byte[] encodePoint(BigInteger[] p) {
		BigInteger zInv = p[2].modInverse(P);
		BigInteger x = p[0].multiply(zInv).mod(P);
		BigInteger y = p[1].multiply(zInv).mod(P);
		byte[] out = new byte[32];
		byte[] be = y.toByteArray();
		for (int i = 0; i < 32 && i < be.length; i++) out[i] = be[be.length - 1 - i];
		if (x.testBit(0)) out[31] |= (byte) 0x80;
		return out;
	}

	private static BigInteger[] scalarMult(BigInteger scalar, BigInteger[] point) {
		BigInteger[] result = IDENTITY;
		for (int i = scalar.bitLength() - 1; i >= 0; i--) {
			result = doublePoint(result);
			if (scalar.testBit(i)) result = addPoints(result, point);
		}
		return result;
	}

	private static BigInteger[] addPoints(BigInteger[] p, BigInteger[] q) {
		BigInteger a = p[1].subtract(p[0]).multiply(q[1].subtract(q[0])).mod(P);
		BigInteger b = p[1].add(p[0]).multiply(q[1].add(q[0])).mod(P);
		BigInteger c = p[3].multiply(D2).mod(P).multiply(q[3]).mod(P);
		BigInteger d = p[2].shiftLeft(1).mod(P).multiply(q[2]).mod(P);
		BigInteger e = b.subtract(a).mod(P);
		BigInteger f = d.subtract(c).mod(P);
		BigInteger g = d.add(c).mod(P);
		BigInteger h = b.add(a).mod(P);
		return new BigInteger[] {
				e.multiply(f).mod(P),
				g.multiply(h).mod(P),
				f.multiply(g).mod(P),
				e.multiply(h).mod(P)
		};
	}

	private static BigInteger[] doublePoint(BigInteger[] p) {
		BigInteger a = p[0].multiply(p[0]).mod(P);
		BigInteger b = p[1].multiply(p[1]).mod(P);
		BigInteger c = p[2].multiply(p[2]).shiftLeft(1).mod(P);
		BigInteger d = a.negate().mod(P);
		BigInteger e = p[0].add(p[1]).pow(2).subtract(a).subtract(b).mod(P);
		BigInteger g = d.add(b).mod(P);
		BigInteger f = g.subtract(c).mod(P);
		BigInteger h = d.subtract(b).mod(P);
		return new BigInteger[] {
				e.multiply(f).mod(P),
				g.multiply(h).mod(P),
				f.multiply(g).mod(P),
				e.multiply(h).mod(P)
		};
	}
}
