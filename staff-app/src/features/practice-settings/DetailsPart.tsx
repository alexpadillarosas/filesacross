import { LAVENDER, PALETTES } from '@filesacross/ui-tokens/palettes';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { nameOfPalette } from '../../api/palette';
import {
  findDetails,
  saveDetails,
  type PracticeDetails,
  type WrongDetail,
} from '../../api/practiceDetails';
import { Choice } from '../../shared/Choice';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { PalettePicture } from '../../shared/PalettePicture';
import { Problem } from '../../shared/Problem';
import { ColourChoice } from './ColourChoice';
import { conflicts, FIELDS, formOf, merge, type DetailsForm } from './form';
import { News } from '../../shared/News';
import { STATES } from '../../shared/states';
import { TIME_ZONES, USUAL_TIME_ZONE } from './timeZones';

interface DetailsPartProps {
  practice: string;
  /** As they were when the page was loaded. */
  start: PracticeDetails;
  onSaved: (now: PracticeDetails) => void;
  onSessionChanged: () => void;
}

/** Which field each is about, in the order of the page. */
const ABOUT = {
  NAME_MISSING: 'name',
  NAME_TOO_LONG: 'name',
  PHONE_WRONG: 'phone',
  SOFTWARE_TOO_LONG: 'software',
  COLOUR_WRONG: 'colour',
} as const satisfies Record<WrongDetail, keyof DetailsForm>;

/** Everything but the Reply Inbox. It can be saved while something is missing. */
export function DetailsPart({ practice, start, onSaved, onSessionChanged }: DetailsPartProps) {
  const { t, i18n } = useTranslation();
  /** What the form began with. The server is told its version, so nothing newer is overwritten. */
  const [base, setBase] = useState(start);
  const [typed, setTyped] = useState(() => formOf(start));
  /** Filled in for a state, and not chosen by this person. */
  const [filledZone, setFilledZone] = useState<string>();
  const [wrong, setWrong] = useState<WrongDetail[]>([]);
  const [problem, setProblem] = useState<string>();
  const [saved, setSaved] = useState(false);
  const [busy, setBusy] = useState(false);

  function change(changed: Partial<DetailsForm>) {
    setTyped((before) => ({ ...before, ...changed }));
    setSaved(false);
  }

  async function save() {
    setBusy(true);
    setWrong([]);
    setProblem(undefined);
    setSaved(false);
    const { name, phone, software, state, timeZone, colour, palette } = typed;
    const answer = await saveDetails(practice, {
      version: base.version,
      name,
      phone,
      software,
      colour,
      ...(state && { state }),
      ...(timeZone && { timeZone }),
      // Without either, the server keeps the one that it has.
      ...(palette ? { palette: nameOfPalette(palette) } : { noPalette: true }),
    }).catch(() => undefined);
    if (answer?.result === 'session-changed') {
      setBusy(false);
      onSessionChanged();
      return;
    }
    if (answer?.result === 'done') {
      setBase(answer.now);
      // What was typed while it was being sent stays.
      setTyped((latest) => merge(latest, typed, formOf(answer.now)));
      setSaved(true);
      onSaved(answer.now);
    } else if (answer?.result === 'refused' && answer.reason === 'details-changed') {
      await showChanges();
    } else if (answer?.result === 'details-wrong') {
      setWrong(answer.wrong);
    } else if (answer?.result === 'refused' && answer.reason === 'practice-suspended') {
      setProblem(t('settings.practice-suspended'));
    } else {
      setProblem(t('settings.problem'));
    }
    setBusy(false);
  }

  /** Somebody else saved first. Nothing that either of them typed is lost. */
  async function showChanges() {
    const now = await findDetails(practice, AbortSignal.timeout(20_000)).catch(() => undefined);
    if (now === 'session-changed') {
      onSessionChanged();
      return;
    }
    if (!now) {
      setProblem(t('settings.problem'));
      return;
    }
    const [before, theirs] = [formOf(base), formOf(now)];
    const list = new Intl.ListFormat(i18n.language).format(
      conflicts(typed, before, theirs).map((field) =>
        t('settings.theirs', {
          field: t(`settings.field.${field}`),
          value: shown(theirs, field) || t('settings.nothing'),
        }),
      ),
    );
    setBase(now);
    setTyped((latest) => merge(latest, before, theirs));
    setProblem(
      list
        ? `${t('settings.details-changed')} ${t('settings.sameField', { list })}`
        : t('settings.details-changed'),
    );
    onSaved(now);
  }

  function shown(form: DetailsForm, field: (typeof FIELDS)[number]): string {
    if (field === 'state' && form.state) {
      return t(`settings.states.${form.state}`);
    }
    if (field === 'timeZone' && form.timeZone) {
      return t(`settings.timeZones.${form.timeZone}`);
    }
    if (field === 'palette' && form.palette) {
      return t(`appearance.palette.name.${form.palette}`);
    }
    return form[field];
  }

  /** The first field on the page that must be corrected takes the focus. */
  const problemOf = (field: keyof DetailsForm) => {
    const found = wrong.find((one) => ABOUT[one] === field);
    return {
      problem: found && t(`settings.wrong.${found}`),
      problemTakesFocus: found !== undefined && found === wrong[0],
    };
  };
  const usual = typed.state && USUAL_TIME_ZONE[typed.state];
  return (
    <form
      noValidate
      className="grid gap-5"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          void save();
        }
      }}
    >
      <h2 className="font-bold">{t('settings.details')}</h2>
      <Field
        kind="text"
        label={t('settings.field.name')}
        help={t('settings.nameHelp')}
        autoComplete="off"
        value={typed.name}
        onChange={(name) => {
          change({ name });
        }}
        {...problemOf('name')}
      />
      <Field
        kind="phone"
        label={t('settings.field.phone')}
        help={t('settings.phoneHelp')}
        autoComplete="off"
        value={typed.phone}
        onChange={(phone) => {
          change({ phone });
        }}
        {...problemOf('phone')}
      />
      <Field
        kind="text"
        label={t('settings.field.software')}
        help={t('settings.softwareHelp')}
        autoComplete="off"
        value={typed.software}
        onChange={(software) => {
          change({ software });
        }}
        {...problemOf('software')}
      />
      <Choice
        label={t('settings.field.state')}
        none={t('settings.choose')}
        value={typed.state}
        options={STATES.map((value) => ({ value, label: t(`settings.states.${value}`) }))}
        onChange={(state) => {
          const free = typed.timeZone === '' || typed.timeZone === filledZone;
          if (state && free) {
            setFilledZone(USUAL_TIME_ZONE[state]);
            change({ state, timeZone: USUAL_TIME_ZONE[state] });
          } else {
            change({ state });
          }
        }}
      />
      <Choice
        label={t('settings.field.timeZone')}
        help={t('settings.timeZoneHelp')}
        none={t('settings.choose')}
        value={typed.timeZone}
        options={TIME_ZONES.map((value) => ({ value, label: t(`settings.timeZones.${value}`) }))}
        onChange={(timeZone) => {
          setFilledZone(undefined);
          change({ timeZone });
        }}
        offer={
          typed.state && usual && typed.timeZone && usual !== typed.timeZone
            ? {
                text: t('settings.unusualZone', {
                  state: t(`settings.states.${typed.state}`),
                  zone: t(`settings.timeZones.${usual}`),
                }),
                label: t('settings.useZone', { zone: t(`settings.timeZones.${usual}`) }),
                value: usual,
              }
            : undefined
        }
      />
      <ColourChoice
        value={typed.colour}
        onChange={(colour) => {
          change({ colour });
        }}
        {...problemOf('colour')}
      />
      <Choice
        label={t('settings.field.palette')}
        help={t('settings.paletteHelp')}
        none={t('settings.paletteNone')}
        value={typed.palette}
        picture={<PalettePicture palette={typed.palette || LAVENDER} />}
        options={PALETTES.map((value) => ({ value, label: t(`appearance.palette.name.${value}`) }))}
        onChange={(palette) => {
          change({ palette });
        }}
      />
      <Problem takesFocus text={problem} />
      <News text={saved ? t('settings.saved') : undefined} />
      <MainButton label={t(busy ? 'settings.saving' : 'settings.save')} busy={busy} />
    </form>
  );
}
