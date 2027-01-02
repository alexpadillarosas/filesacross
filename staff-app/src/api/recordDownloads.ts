import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf, type OpenResult } from './requests';

type Schemas = components['schemas'];

/** What came at one time. */
export type ReceivedRound = Schemas['ReceivedRound'];
export type ReceivedFile = Schemas['ReceivedFile'];
export type FileDownload = Schemas['FileDownload'];

/** So long after "try again soon", in milliseconds. */
const SOON = 1000;

/** No answer came. So nobody knows whether it was recorded. */
export class NoAnswer extends Error {}

/**
 * Where the browser gets one file, for about a minute. Each time is recorded as a download. Rejects
 * when there is no address, and then nothing was recorded, unless it is a {@link NoAnswer}.
 */
export async function askForFile(
  practice: string,
  request: string,
  file: string,
  email: string,
): Promise<OpenResult<FileDownload>> {
  const ask = async () => {
    // The server gives up before this: see LONGEST in RecordDownloads.java.
    const signal = AbortSignal.timeout(30_000);
    const answer = await api
      .POST('/api/staff/practices/{practice}/requests/{request}/files/{file}/download', {
        params: { path: { practice, request, file } },
        body: { openedBy: email },
        signal,
      })
      .catch((error: unknown) => {
        throw new NoAnswer('No answer', { cause: error });
      });
    return { ...answer, signal };
  };
  let { data, error, signal } = await ask();
  if (error?.code === 'temporarily-unavailable') {
    // Colleagues download at the same moment, which is over soon.
    await new Promise((resolve) => setTimeout(resolve, SOON));
    ({ data, error, signal } = await ask());
  }
  return data?.address
    ? { result: 'done', shown: data }
    : refusalOf(error, practice, email, signal);
}
