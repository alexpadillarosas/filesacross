import type { components } from './generated/staff';

type Schemas = components['schemas'];

/** Why the browser or the device gave nothing. "present": it has a passkey of this account already. */
export type NoPasskey = 'cancelled' | 'present' | 'unsupported' | 'other-address';

function bytesOf(text: string): Uint8Array<ArrayBuffer> {
  const base64 = text.replaceAll('-', '+').replaceAll('_', '/');
  return Uint8Array.from(atob(base64), (sign) => sign.charCodeAt(0));
}

const textOf = (bytes: ArrayBuffer) =>
  btoa(Array.from(new Uint8Array(bytes), (byte) => String.fromCharCode(byte)).join(''))
    .replaceAll('+', '-')
    .replaceAll('/', '_')
    .replace(/=+$/, '');

/** By hand, because the browsers' own way to do it is missing in some that know passkeys. */
const listed = (ids: string[]) =>
  ids.map((id) => ({ type: 'public-key' as const, id: bytesOf(id) }));

async function ask(
  question: () => Promise<Credential | null>,
): Promise<PublicKeyCredential | NoPasskey> {
  if (!('PublicKeyCredential' in window)) {
    return 'unsupported';
  }
  try {
    const answer = await question();
    return answer instanceof PublicKeyCredential ? answer : 'cancelled';
  } catch (reason) {
    const name = reason instanceof DOMException ? reason.name : '';
    if (name === 'InvalidStateError') {
      return 'present';
    }
    // The page isn't at the address that passkeys are made for, or not on a secure page.
    if (name === 'SecurityError') {
      return 'other-address';
    }
    // Also for a device that can't check who uses it. The browser doesn't say which it was.
    return name === 'NotSupportedError' || name === 'ConstraintError' ? 'unsupported' : 'cancelled';
  }
}

/** The device must check a fingerprint, a face or a PIN, and keep the passkey itself. */
export async function makeOnDevice(
  question: Schemas['NewPasskeyQuestion'],
): Promise<{ clientData: string; attestation: string } | NoPasskey> {
  const { challenge, address, owner, email, algorithms, present, seconds } = question;
  const made = await ask(() =>
    navigator.credentials.create({
      publicKey: {
        challenge: bytesOf(challenge),
        rp: { id: address, name: 'FilesAcross' },
        user: { id: bytesOf(owner), name: email, displayName: email },
        pubKeyCredParams: algorithms.map((alg) => ({ type: 'public-key', alg })),
        excludeCredentials: listed(present),
        authenticatorSelection: {
          residentKey: 'required',
          requireResidentKey: true,
          userVerification: 'required',
        },
        attestation: 'none',
        timeout: seconds * 1000,
      },
    }),
  );
  if (typeof made === 'string') {
    return made;
  }
  const { clientDataJSON, attestationObject } = made.response as AuthenticatorAttestationResponse;
  return { clientData: textOf(clientDataJSON), attestation: textOf(attestationObject) };
}

export async function askDevice(
  question: Schemas['PasskeyQuestion'],
): Promise<Schemas['PasskeyUse'] | NoPasskey> {
  const { challenge, address, allowed, seconds } = question;
  const used = await ask(() =>
    navigator.credentials.get({
      publicKey: {
        challenge: bytesOf(challenge),
        rpId: address,
        allowCredentials: listed(allowed),
        userVerification: 'required',
        timeout: seconds * 1000,
      },
    }),
  );
  if (typeof used === 'string') {
    return used;
  }
  const { clientDataJSON, authenticatorData, signature, userHandle } =
    used.response as AuthenticatorAssertionResponse;
  return {
    credential: textOf(used.rawId),
    clientData: textOf(clientDataJSON),
    authenticatorData: textOf(authenticatorData),
    signature: textOf(signature),
    ...(userHandle && { userHandle: textOf(userHandle) }),
  };
}
