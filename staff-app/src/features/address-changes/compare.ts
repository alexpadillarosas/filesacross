/** Where anybody can have an address, so the part after the @ says nothing about whose it is. */
const FREE = new Set([
  'aol.com',
  'bigpond.com',
  'bigpond.net.au',
  'gmail.com',
  'gmx.com',
  'googlemail.com',
  'hotmail.com',
  'hotmail.com.au',
  'icloud.com',
  'iinet.net.au',
  'live.com',
  'live.com.au',
  'mail.com',
  'me.com',
  'msn.com',
  'optusnet.com.au',
  'outlook.com',
  'outlook.com.au',
  'proton.me',
  'protonmail.com',
  'tpg.com.au',
  'yahoo.com',
  'yahoo.com.au',
  'ymail.com',
]);

const domainOf = (email: string) => email.slice(email.lastIndexOf('@') + 1);

/** What somebody should look at twice, because addresses that look alike are the usual trick. */
export function warningsAbout(oldEmail: string, newEmail: string): ('freeMail' | 'otherDomain')[] {
  const domain = domainOf(newEmail);
  return [
    ...(domain === domainOf(oldEmail) ? [] : (['otherDomain'] as const)),
    ...(FREE.has(domain) ? (['freeMail'] as const) : []),
  ];
}

/**
 * The new address in three parts. Only the one in the middle isn't in the old one at that place. It
 * is empty when the new one only lacks something, and then the first part ends at that place.
 */
export function differenceOf(oldEmail: string, newEmail: string): [string, string, string] {
  const most = Math.min(oldEmail.length, newEmail.length);
  let start = 0;
  while (start < most && oldEmail[start] === newEmail[start]) {
    start++;
  }
  let end = 0;
  while (
    end < most - start &&
    oldEmail[oldEmail.length - 1 - end] === newEmail[newEmail.length - 1 - end]
  ) {
    end++;
  }
  const after = newEmail.length - end;
  return [newEmail.slice(0, start), newEmail.slice(start, after), newEmail.slice(after)];
}
