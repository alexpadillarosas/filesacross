import { useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import type { PaperScan } from '../../api/paperForms';
import type { OpenedRequest } from '../../api/requests';
import { longDate } from '../../shared/dates';
import { isolated } from '../../shared/isolated';
import { LINK } from '../../shared/link';
import { News } from '../../shared/News';
import { Problem } from '../../shared/Problem';
import { sizeOf } from '../../shared/size';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';
import { useMomentText } from '../../shared/useMomentText';
import { ConfirmPaper } from './ConfirmPaper';
import { ScanFile } from './ScanFile';
import { usePaperScan } from './usePaperScan';

interface PaperFormProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  /** Something was done here, so the page is loaded again. */
  onChanged: () => void;
  /** The server knows something newer than this page. */
  onOld: () => void;
  onSessionChanged: () => void;
}

/** Unsure: no answer came, so nobody knows whether it was saved. */
type End = 'saved' | 'form-signed' | 'request-changed' | 'unsure';

/** The form of this one Request on paper: to print and attach it, or what was signed there. */
export function PaperForm(props: PaperFormProps) {
  const { practice, email, request, onChanged, onSessionChanged } = props;
  const { t, i18n } = useTranslation();
  /** What came of it on this page, which is loaded again then. */
  const [end, setEnd] = useState<End>();
  const { paperForm, status } = request;
  const isWaiting = status === 'WAITING_FOR_SIGNATURE';
  const practiceName = isolated(request.oldPractice.name);
  const why =
    end === 'request-changed' && paperForm
      ? 'other-saved'
      : end !== 'unsure'
        ? end
        : paperForm && 'perhaps-saved';
  // Each has its place, so that what was typed stays when one of them comes or goes.
  return (
    <>
      <Problem takesFocus text={why && why !== 'saved' ? t(`paper.ended.${why}`) : undefined} />
      {end === 'saved' && (
        <News
          takesFocus
          text={[
            t('paper.saved', { practice: practiceName }),
            request.othersWait && t('paper.others'),
          ]
            .filter(Boolean)
            .join(' ')}
        />
      )}
      {isWaiting && !paperForm && end !== 'saved' && (
        <ToSign
          {...props}
          onEnd={(how) => {
            setEnd(how);
            if (how) {
              onChanged();
            }
          }}
        />
      )}
      {paperForm && (
        <section className="grid justify-items-start gap-3">
          <h2 className="text-lg font-bold">{t('signedForm.heading')}</h2>
          <p className="wrap-anywhere">
            {t('paper.signed', {
              date: longDate(paperForm.signedOn, i18n.language),
              person: paperForm.by ?? t('emailForm.somebody'),
            })}
          </p>
          <p className="text-soft">{t('paper.noProof')}</p>
          <ScanFile
            practice={practice}
            request={request.id}
            email={email}
            reference={request.reference}
            kind={paperForm.kind}
            onSessionChanged={onSessionChanged}
          />
        </section>
      )}
    </>
  );
}

interface ToSignProps extends PaperFormProps {
  /** Nothing when somebody tries again. */
  onEnd: (how: End | undefined) => void;
}

function ToSign(props: ToSignProps) {
  const { practice, email, request, onOld, onSessionChanged } = props;
  const { t } = useTranslation();
  const scans = usePaperScan(practice, request.id, email, onOld, onSessionChanged);
  const { scan, sending } = scans;
  const [isWanted, setWanted] = useState(false);
  const isThere = sending !== undefined || Boolean(scan?.file ?? scan?.refused);
  return (
    <section className="grid grid-cols-1 justify-items-start gap-3">
      <h2 className="text-lg font-bold">{t('paper.title')}</h2>
      <p className="wrap-anywhere">
        {t('paper.help', { practice: isolated(request.oldPractice.name) })}
      </p>
      <Problem text={scans.isUnknown ? t('paper.notLoaded') : undefined} />
      {scan && !scan.canPrint && <p>{t('paper.off')}</p>}
      {scan?.canPrint && !scan.canAttach && <p>{t('paper.noScans')}</p>}
      {scan?.canPrint && (
        <Link to={`/requests/${request.id}/form`} className={LINK}>
          {t('paper.printForm')}
        </Link>
      )}
      {scan?.canAttach &&
        (isWanted || isThere ? (
          <Attach {...props} scans={scans} scan={scan} />
        ) : (
          <TextButton
            label={t('paper.attach')}
            onClick={() => {
              setWanted(true);
            }}
          />
        ))}
    </section>
  );
}

interface AttachProps extends ToSignProps {
  scans: ReturnType<typeof usePaperScan>;
  scan: PaperScan;
}

function Attach({ practice, email, request, scans, scan, ...on }: AttachProps) {
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  const limitText = useLimitText('paper.limit');
  const input = useRef<HTMLInputElement>(null);
  /** The scan that somebody looked at on this page. */
  const [seen, setSeen] = useState<string>();
  const { sending, notSent, isRemoving } = scans;
  const { file, refused, limits, keptUntil } = scan;
  /**
   * The one that they had opened before they came to this page. What the server says later counts
   * from the moment that it sends the scan, and nobody knows yet whether that arrived here.
   */
  const [known] = useState(scan.lookedAt ? file?.id : undefined);
  const size = sizeOf(limits.size, i18n.language);
  const why = `paper.refused.${refused ?? ''}`;
  const isReady = file?.state === 'READY' && !sending;
  return (
    <>
      <h3 className="font-bold wrap-anywhere">
        {t('paper.attachHeading', { practice: isolated(request.oldPractice.name) })}
      </h3>
      <p>{t('paper.kinds', { size })}</p>
      <div aria-live="polite" className="grid gap-3 wrap-anywhere">
        {sending && (
          <p>{t('paper.sending', { file: isolated(sending.name), percent: sending.done })}</p>
        )}
        {!sending && file?.state === 'UPLOADING' && <p>{t('paper.unfinished')}</p>}
        {!sending && file?.state === 'CHECKING' && (
          <p>
            {t('paper.checking')} {file.late && t('paper.late')}
          </p>
        )}
        {!sending && !file && refused && (
          <p className="rounded-xl bg-needbg px-4 py-3 text-need">
            {i18n.exists(why) ? t(why as 'paper.refused.VIRUS') : t('paper.refused.OTHER')}{' '}
            {t('paper.again')}
          </p>
        )}
        {isReady && <p>{t('paper.lookFirst')}</p>}
      </div>
      {isReady && (
        <ScanFile
          key={file.id}
          practice={practice}
          request={request.id}
          email={email}
          reference={request.reference}
          kind={file.kind}
          onSeen={() => {
            setSeen(file.id);
          }}
          onSessionChanged={on.onSessionChanged}
        />
      )}
      {isReady && file.kind !== 'PDF' && <p className="text-soft">{t('paper.cannotSee')}</p>}
      {isReady && (known === file.id || seen === file.id) && (
        <ConfirmPaper
          key={`confirm ${file.id}`}
          practice={practice}
          email={email}
          request={request}
          file={file.id}
          onStart={() => {
            on.onEnd(undefined);
          }}
          onConfirmed={() => {
            on.onEnd('saved');
          }}
          onChanged={() => {
            scans.askNow();
            on.onOld();
          }}
          onUnsure={() => {
            on.onEnd('unsure');
          }}
          onClosed={on.onEnd}
          onSessionChanged={on.onSessionChanged}
        />
      )}
      {!sending && keptUntil && (
        <p className="text-soft">{t('paper.keptUntil', { time: momentText(keptUntil) })}</p>
      )}
      <Problem
        text={
          notSent &&
          (notSent.why === 'LIMIT'
            ? limitText(notSent)
            : t(`paper.notSent.${notSent.why}`, { size }))
        }
      />
      <TextButton
        label={t(file || refused ? 'paper.chooseAnother' : 'paper.choose')}
        busy={sending !== undefined || isRemoving}
        onClick={() => {
          input.current?.click();
        }}
      />
      {/* The button opens it, so it isn't a second place for the keyboard. */}
      <input
        ref={input}
        type="file"
        className="hidden"
        aria-label={t('paper.choose')}
        accept={limits.endings.map((ending) => `.${ending}`).join(',')}
        onChange={({ target }) => {
          const [chosen] = target.files ?? [];
          if (chosen) {
            scans.choose(chosen);
          }
          // So that the same file can be chosen again.
          target.value = '';
        }}
      />
      {file && !sending && (
        <TextButton
          label={t('paper.remove')}
          busy={isRemoving}
          onClick={() => {
            scans.remove(file.id);
          }}
        />
      )}
    </>
  );
}
