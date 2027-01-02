/** What authenticator apps read from the QR code: their "Key Uri Format". */
export function authenticatorAddress(issuer: string, email: string, key: string): string {
  const from = encodeURIComponent(issuer);
  return `otpauth://totp/${from}:${encodeURIComponent(email)}?secret=${key}&issuer=${from}`;
}
