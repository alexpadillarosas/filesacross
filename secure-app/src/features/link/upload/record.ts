import type { Released } from '../../../api/releases';
import type { RefusedWhy, UploadedFiles } from '../../../api/uploads';
import type { ShownFile, UploadView } from './uploads';

/**
 * What a page still knows of the record that it sent, once its link has ended. Only this page knows
 * it, until the time of the visit is over or the page is left.
 */
export interface SentRecord {
  /** Only the first name. Empty when the practice doesn't know it. */
  patient: string;
  /** Who sent the files, as it was typed. */
  sender: string;
  /** Unknown when the answer to "Send records" was lost. */
  sentAt: string | undefined;
  files: (Pick<ShownFile, 'key' | 'id' | 'name' | 'size'> & {
    /** Left out when all were sent together. */
    at?: string;
  })[];
  leftOut: Missing[];
}

/** Nothing unless the files were sent, or perhaps were. */
export function recordOf(
  { known, files, refused, sending, problems, name }: UploadView,
  patient: string | undefined,
): SentRecord | undefined {
  if (typeof known === 'string' || patient === undefined) {
    return undefined;
  }
  if (!known.sent && !sending && !problems.includes('not-sent')) {
    return undefined;
  }
  return {
    patient: firstNameOf(patient),
    sender: known.sent?.name ?? name.trim(),
    sentAt: known.sent?.at,
    files: files.map(({ key, id, name, size }) => ({ key, id, name, size })),
    leftOut: [
      // With a link for missing files, the last page lists all that are missing.
      ...(known.adding ? missingIn(known.adding) : []),
      ...refused.filter((file) => file.leftOut),
    ],
  };
}

const firstNameOf = (patient: string) => patient.trim().split(/\s/)[0] ?? '';

type Adding = NonNullable<UploadedFiles['adding']>;

/**
 * What the server says that arrived with this link. It doesn't say who sent it, and sends null for
 * what it doesn't know.
 */
export const arrivedOf = ({ sent, patientName }: Adding): SentRecord => ({
  patient: firstNameOf(patientName ?? ''),
  sender: '',
  sentAt: undefined,
  files: sent.map((file, at) => ({ ...file, key: `sent-${at}`, id: undefined })),
  leftOut: [],
});

/** Everything that was left out, in the order of the times when the rest arrived. */
export const missingIn = ({ missing }: Adding): Missing[] =>
  missing.map(({ name, why, inner }, at) => ({
    ...{ key: `missing-${at}`, why },
    name: name ?? undefined,
    inner: inner ?? undefined,
  }));

/**
 * Only what the practice has. Nothing when it has a file that this page never heard of, because
 * then the list would say too little. Nothing either when none is here any more: it got them, and
 * an empty list would look as if it hadn't.
 */
export function receivedOf(record: SentRecord, released: Released): SentRecord | undefined {
  const ids = new Set(released.files);
  const files = record.files.filter(({ id }) => id !== undefined && ids.has(id));
  return ids.size > 0 && files.length === ids.size ? { ...record, files } : undefined;
}

/** A file that is missing. Its name is unknown when it was left out in another window. */
export interface Missing {
  key: string;
  name?: string | undefined;
  why: RefusedWhy;
  inner?: string | undefined;
}

/**
 * What is missing, as the practice and the receipt say it: as many, and for the same reasons. The
 * page only adds the names that it knows. So a file about somebody else, which nobody misses, isn't
 * in it.
 */
export function missingOf(whys: readonly RefusedWhy[], known: SentRecord['leftOut']): Missing[] {
  const left = [...known];
  return whys.map((why, index) => {
    const at = left.findIndex((file) => file.why === why);
    const [file] = at < 0 ? [] : left.splice(at, 1);
    return file ?? { key: `unknown-${index}`, why };
  });
}
