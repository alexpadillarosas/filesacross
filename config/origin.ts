const TEST_HOST =
  /^([\d.]+|\[.*|[^.]+|(.*\.)?(localhost|local|test|example|invalid|internal)|(.*\.)?example\.(com|net|org))$/;

/**
 * Reads the address of an app from the environment. A production build stops when it is missing or
 * is a test address. The message names the setting, never its value (Q-29).
 */
export function readOrigin(
  setting: string,
  environment: Record<string, string | undefined>,
  production: boolean,
): string {
  const value = environment[setting]?.trim();
  if (!value) {
    throw new Error(`${setting} is missing`);
  }
  if (!isOrigin(value)) {
    throw new Error(`${setting} must be a web address without a path, starting with http or https`);
  }
  if (production && !isPublicHttpsOrigin(value)) {
    throw new Error(`${setting} must be a public https address without a path`);
  }
  return value;
}

function isOrigin(value: string): boolean {
  return /^https?:\/\/[^/?#@\s]+$/.test(value) && URL.canParse(value);
}

/** URL writes a host without capitals, so an address with capitals differs here. */
function isPublicHttpsOrigin(value: string): boolean {
  const { hostname } = new URL(value);
  return value === `https://${hostname}` && !hostname.endsWith('.') && !TEST_HOST.test(hostname);
}

/** The port of an address, also when it is the usual one and so not written. */
export function portOf(origin: string): number {
  const { port, protocol } = new URL(origin);
  return Number(port) || (protocol === 'https:' ? 443 : 80);
}
