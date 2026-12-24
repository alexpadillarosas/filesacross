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
  if (production && !isPublicHttpsOrigin(value)) {
    throw new Error(`${setting} must be a public https address without a path`);
  }
  return value;
}

function isPublicHttpsOrigin(value: string): boolean {
  if (!URL.canParse(value)) {
    return false;
  }
  const address = new URL(value);
  return value === `https://${address.hostname}` && !TEST_HOST.test(address.hostname);
}
