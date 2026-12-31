import { createContext } from 'react';

/**
 * Nothing where names can be seen. Beside the Map, while they are hidden there, it shows the details
 * after all, and then goes to one of them.
 *
 * @param place the ID of what somebody wants to read or do
 */
export const WithoutNames = createContext<((place: string) => void) | undefined>(undefined);
