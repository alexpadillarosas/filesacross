import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  countOpenRequests,
  findSettings,
  saveSetting,
  type SettingNow,
  type Wanted,
} from '../../api/settings';
import { Choice } from '../../shared/Choice';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { Tick } from '../../shared/Tick';
import { useLimitText } from '../../shared/useLimitText';
import { EarlierValues } from './EarlierValues';
import { useSettingText } from './useSettingText';
import { CHOICES, effectOf, isOwn, NOTES, numberIn } from './values';

export interface SettingRowProps {
  practice: string | undefined;
  /** Of whoever is signed in. */
  email: string;
  now: SettingNow;
  /** With the others, because some must fit each other. */
  all: SettingNow[];
  onChanged: (now: SettingNow) => void;
  onSaved: () => void;
  onSessionChanged: () => void;
}

interface ChangeSettingProps extends Omit<SettingRowProps, 'onSaved'> {
  name: string;
  /** With whether it counts for everything that runs, too. */
  onSaved: (now: SettingNow, everywhere: boolean) => void;
  onClose: () => void;
}

/** The form for another value. The server checks it again. */
export function ChangeSetting(props: ChangeSettingProps) {
  const { practice, email, now, all, name } = props;
  const { onChanged, onSaved, onClose, onSessionChanged } = props;
  const { t } = useTranslation();
  const { valueText, rangeText } = useSettingText();
  const limitText = useLimitText('limits.limit');
  const [typed, setTyped] = useState(String(now.value));
  const [isStandard, setStandard] = useState(false);
  const [isForOpenWork, setForOpenWork] = useState(false);
  /** About the field, and about everything else. */
  const [wrong, setWrong] = useState<string>();
  const [problem, setProblem] = useState<string>();
  const [news, setNews] = useState<string>();
  const [busy, setBusy] = useState(false);
  /** Nothing until it is known. Counted for each form that opens, so it is fresh. */
  const [open, setOpen] = useState<{ count: number | undefined }>();
  const { setting, unit, openWork } = now;
  const isOfPractice = practice !== undefined;
  const canBeStandard = isOwn(now, isOfPractice);
  const wantsStandard = canBeStandard && isStandard;
  const wanted = wantsStandard ? now.standard : numberIn(typed);
  const note = NOTES.find((one) => one === setting);

  useEffect(() => {
    const closed = new AbortController();
    async function count() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const found = await countOpenRequests(practice, setting, signal);
      if (!closed.signal.aborted) {
        setOpen({ count: found });
      }
    }
    if (openWork) {
      void count();
    }
    return () => {
      closed.abort();
    };
  }, [practice, setting, openWork]);

  const forget = () => {
    setWrong(undefined);
    setProblem(undefined);
    setNews(undefined);
  };

  async function send() {
    forget();
    if (wanted === undefined || wanted < now.lowest || wanted > now.highest) {
      setWrong(
        unit === 'CHOICE'
          ? t('limits.wrongChoice')
          : t('limits.wrongValue', { range: rangeText(now) }),
      );
      return;
    }
    // One that only follows the standard value can still be kept as a chosen one.
    if (canBeStandard && !wantsStandard && wanted === now.value && !isForOpenWork) {
      setNews(t('limits.same'));
      return;
    }
    setBusy(true);
    const what: Wanted = wantsStandard ? { standard: true } : { value: wanted };
    const answer = await saveSetting(practice, now, what, isForOpenWork, email).catch(
      () => ({ result: 'problem' }) as const,
    );
    if (answer.result === 'saved') {
      onSaved(answer.now, answer.everywhere);
      return;
    }
    switch (answer.result) {
      case 'out-of-range':
        setWrong(
          t('limits.out-of-range', { range: rangeText(now, answer.lowest, answer.highest) }),
        );
        break;
      case 'contradicts':
        setWrong(
          t('limits.contradicts', {
            other: t(`limits.name.${answer.other}`),
            value: valueText(
              all.find((one) => one.setting === answer.other) ?? now,
              answer.otherValue,
            ),
            range: rangeText(now, answer.lowest, answer.highest),
          }),
        );
        break;
      case 'limit':
        setProblem(limitText(answer));
        break;
      case 'changed':
        await showNewer();
        break;
      case 'session-changed':
        setProblem(t('limits.problem'));
        onSessionChanged();
        break;
      default:
        setProblem(t(`limits.${answer.result}`));
    }
    setBusy(false);
  }

  /** What was typed stays. */
  async function showNewer() {
    const found = await findSettings(practice, AbortSignal.timeout(20_000)).catch(() => undefined);
    const newer =
      typeof found === 'object' ? found.find((one) => one.setting === setting) : undefined;
    if (newer) {
      onChanged(newer);
      setProblem(t('limits.changed'));
    } else {
      setProblem(t('limits.problem'));
      if (found === 'session-changed') {
        onSessionChanged();
      }
    }
  }

  return (
    <form
      noValidate
      aria-label={name}
      className="grid gap-4"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          void send();
        }
      }}
    >
      {!wantsStandard &&
        (setting === 'WHO_MAY_CONFIRM' ? (
          <Choice
            label={t(`limits.newValue.${unit}`)}
            none={t('limits.choose')}
            value={typed}
            startsWithFocus
            readOnly={busy}
            options={CHOICES[setting].map((value) => ({
              value: String(value),
              label: valueText(now, value),
            }))}
            onChange={(value) => {
              forget();
              setTyped(value);
            }}
            problem={wrong}
          />
        ) : (
          <Field
            kind="number"
            label={t(`limits.newValue.${unit}`)}
            help={[
              t('limits.newValueHelp', { range: rangeText(now) }),
              ...(now.lowest === 0 ? [t('limits.noneHelp')] : []),
              ...(canBeStandard ? [] : [t('limits.keepHelp')]),
            ].join(' ')}
            autoComplete="off"
            value={typed}
            startsWithFocus
            readOnly={busy}
            onChange={(value) => {
              forget();
              setTyped(value);
            }}
            problem={wrong}
          />
        ))}
      {canBeStandard && (
        <Tick
          label={t('limits.standard', { value: valueText(now, now.standard) })}
          {...(isOfPractice && { help: t('limits.standardHelp') })}
          checked={isStandard}
          readOnly={busy}
          // The field that has its place otherwise isn't there.
          problem={wantsStandard ? wrong : undefined}
          onChange={(checked) => {
            forget();
            setStandard(checked);
          }}
        />
      )}
      {openWork && (
        <Tick
          label={t('limits.openWork')}
          help={[
            t(isOfPractice ? 'limits.openWorkHelp' : 'limits.openWorkHelpAll'),
            !open
              ? t('limits.openCounting')
              : open.count === undefined
                ? t('limits.openUnknown')
                : t('limits.openCount', { count: open.count }),
          ].join(' ')}
          checked={isForOpenWork}
          readOnly={busy}
          onChange={(checked) => {
            forget();
            setForOpenWork(checked);
          }}
        />
      )}
      <p className="text-sm text-soft">
        {[t(`limits.running.${effectOf(now)}`), ...(note ? [t(`limits.note.${note}`)] : [])].join(
          ' ',
        )}
      </p>
      <News takesFocus text={news} />
      <Problem takesFocus text={problem} />
      <MainButton label={t(busy ? 'limits.saving' : 'limits.save')} busy={busy} />
      <TextButton label={t('limits.close')} busy={busy} onClick={onClose} />
      <EarlierValues
        practice={practice}
        // Another list after somebody else has changed it.
        key={`${String(now.value)} ${now.source}`}
        now={now}
        onUse={(value, wasStandard) => {
          if (!busy) {
            forget();
            setStandard(wasStandard && value === now.standard);
            setTyped(String(value));
            setNews(t('limits.usedAgain', { value: valueText(now, value) }));
          }
        }}
        onSessionChanged={onSessionChanged}
      />
    </form>
  );
}
