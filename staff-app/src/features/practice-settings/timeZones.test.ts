import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import { TIME_ZONES, USUAL_TIME_ZONE } from './timeZones';
import { STATES } from '../../shared/states';

/** The tests run in the main folder of the project. */
const read = (file: string) => readFileSync(file, 'utf8');

/** The server has the same lists. Its own tests compare them with the database. */
it('has the states and time zones of the server', () => {
  const { schemas } = (
    JSON.parse(read('server/openapi/staff.json')) as {
      components: {
        schemas: {
          AustralianState: { enum: string[] };
          PracticeDetails: { properties: { timeZone: { enum: string[] } } };
        };
      };
    }
  ).components;
  expect([...STATES].sort()).toEqual(schemas.AustralianState.enum.sort());
  expect([...TIME_ZONES].sort()).toEqual(schemas.PracticeDetails.properties.timeZone.enum.sort());
});

it('has the same usual time zone for each state as the server', () => {
  const source = read('core/src/main/java/com/filesacross/core/details/AustralianState.java');
  const usual = [...source.matchAll(/^ {2}([A-Z]+)\("([^"]+)"\)[,;]$/gm)].map(([, state, zone]) => [
    state,
    zone,
  ]);
  expect(Object.fromEntries(usual)).toEqual(USUAL_TIME_ZONE);
});
