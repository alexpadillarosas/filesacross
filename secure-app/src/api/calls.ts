/** There were too many calls from this address in this minute, so nothing was decided or changed. */
export class TooManyCalls extends Error {
  readonly wait: number;

  /** @param response says how long to wait. */
  constructor(response: Response) {
    super('Too many calls');
    this.wait = (Number(response.headers.get('Retry-After')) || 60) * 1000;
  }
}
