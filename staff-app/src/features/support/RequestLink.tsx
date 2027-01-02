import { Link } from 'react-router';
import { LINK } from '../../shared/link';

/** To the page that asks first. It knows the Reference from here, and nothing of the Request. */
export function RequestLink({ request, reference }: { request: string; reference: string }) {
  return (
    <Link to={`/support/requests/${request}`} state={{ reference }} className={LINK}>
      {reference}
    </Link>
  );
}
