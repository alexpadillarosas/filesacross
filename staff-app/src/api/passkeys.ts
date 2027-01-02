import { api } from './client';
import { askDevice, makeOnDevice, type NoPasskey } from './device';
import type { components } from './generated/staff';
import { sessionChanged } from './sessionChanged';

type Schemas = components['schemas'];
export type Passkey = Schemas['PasskeyListed'];
export type Passkeys = Schemas['Passkeys'];
export type NewPasskeyQuestion = Schemas['NewPasskeyQuestion'];

const REASONS = [
  'too-many-tries',
  'link-refused',
  'name-missing',
  'name-too-long',
  'passkeys-full',
  'passkey-needed',
  'not-found',
  'question-ended',
  'list-changed',
  'passkey-unsuitable',
] as const;
export type Refusal = 'session-changed' | 'refused' | (typeof REASONS)[number];
/** Before there are two passkeys in use. Afterwards one of them confirms each change. */
export interface Typed {
  password: string;
  code: string;
}
/** In a session, or with a link of the private command, which this browser has opened. */
export type Where = 'session' | 'link';

const wait = () => AbortSignal.timeout(20_000);

/** Throws when the server didn't decide. */
function reasonOf(error: { code: string } | undefined): Refusal {
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  if (error?.code === 'sign-in-refused' || error?.code === 'bad-request') {
    return 'refused';
  }
  const reason = REASONS.find((one) => one === error?.code);
  if (!reason) {
    throw new Error('No useful answer');
  }
  return reason;
}

/** Everything here rejects when the server didn't decide. */
export async function listPasskeys(signal: AbortSignal): Promise<Passkeys | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/passkeys', { signal });
  if (data?.passkeys) {
    return data;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

/** What the person shows for a change. Without typed details, a passkey in use answers. */
async function proofFor(
  typed: Typed | undefined,
  removed: string | undefined,
): Promise<Schemas['PasskeyProof'] | Refusal | NoPasskey> {
  if (typed) {
    return typed;
  }
  const { data, error } = await api.POST('/api/staff/passkeys/confirmation', {
    body: removed ? { passkey: removed } : {},
    signal: wait(),
  });
  if (!data?.challenge) {
    return reasonOf(error);
  }
  const use = await askDevice(data);
  return typeof use === 'string' ? use : { use };
}

/** What the device needs. In a session the person shows first who they are. */
export async function startPasskey(
  where: Where,
  name: string,
  typed?: Typed,
): Promise<NewPasskeyQuestion | Refusal | NoPasskey> {
  if (where === 'link') {
    const { data, error } = await api.POST('/api/staff/set-up/passkeys/new', {
      body: { name },
      signal: wait(),
    });
    return data?.challenge ? data : reasonOf(error);
  }
  const proof = await proofFor(typed, undefined);
  if (typeof proof === 'string') {
    return proof;
  }
  const { data, error } = await api.POST('/api/staff/passkeys/new', {
    body: { name, proof },
    signal: wait(),
  });
  return data?.challenge ? data : reasonOf(error);
}

/** The device makes it, and the server keeps it. It doesn't count before its first use. */
export async function makePasskey(
  where: Where,
  name: string,
  question: NewPasskeyQuestion,
): Promise<{ id: string } | Refusal | NoPasskey> {
  const made = await makeOnDevice(question);
  if (typeof made === 'string') {
    return made;
  }
  const { data, error } = await api.POST(
    where === 'link' ? '/api/staff/set-up/passkeys' : '/api/staff/passkeys',
    { body: { name, ...made }, signal: wait() },
  );
  return data?.id ? data : reasonOf(error);
}

/**
 * Signs in with a new passkey, so that it counts. "endsOldWay" says whether the page has warned that
 * this ends the old way, and "list-changed" that it should have, or shouldn't. "finished" is known only for a link: with one of
 * the two passkeys nobody is signed in yet.
 */
export async function firstUse(
  where: Where,
  passkey: string,
  endsOldWay: boolean,
): Promise<{ finished: boolean } | Refusal | NoPasskey> {
  if (where === 'link') {
    const asked = await api.POST('/api/staff/set-up/passkeys/first-use/question', {
      body: { passkey },
      signal: wait(),
    });
    if (!asked.data?.challenge) {
      return reasonOf(asked.error);
    }
    const use = await askDevice(asked.data);
    if (typeof use === 'string') {
      return use;
    }
    const { data, error } = await api.POST('/api/staff/set-up/passkeys/first-use', {
      body: { passkey, endsOldWay, ...use },
      signal: wait(),
    });
    return typeof data?.finished === 'boolean' ? data : reasonOf(error);
  }
  const params = { path: { passkey } };
  const asked = await api.POST('/api/staff/passkeys/{passkey}/first-use/question', {
    params,
    signal: wait(),
  });
  if (!asked.data?.challenge) {
    return reasonOf(asked.error);
  }
  const use = await askDevice(asked.data);
  if (typeof use === 'string') {
    return use;
  }
  const { error, response } = await api.POST('/api/staff/passkeys/{passkey}/first-use', {
    params,
    body: { endsOldWay, ...use },
    signal: wait(),
  });
  return response.status === 204 ? { finished: true } : reasonOf(error);
}

export async function removePasskey(
  passkey: string,
  typed?: Typed,
): Promise<'removed' | Refusal | NoPasskey> {
  const proof = await proofFor(typed, passkey);
  if (typeof proof === 'string') {
    return proof;
  }
  const { error, response } = await api.POST('/api/staff/passkeys/{passkey}/remove', {
    params: { path: { passkey } },
    body: proof,
    signal: wait(),
  });
  return response.status === 204 ? 'removed' : reasonOf(error);
}

/** On the page for signing in. */
export async function signInWithPasskey(): Promise<'signed-in' | Refusal | NoPasskey> {
  const { data, error } = await api.POST('/api/staff/session/passkey/question', { signal: wait() });
  if (!data?.challenge) {
    return reasonOf(error);
  }
  const use = await askDevice(data);
  if (typeof use === 'string') {
    return use;
  }
  const answer = await api.POST('/api/staff/session/passkey', { body: use, signal: wait() });
  return answer.response.status === 204 ? 'signed-in' : reasonOf(answer.error);
}
