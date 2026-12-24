import { PrimeReactProvider } from 'primereact/api';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { StatusPage } from './features/status/StatusPage';
import './i18n';

const root = document.getElementById('root');
if (root) {
  createRoot(root).render(
    <StrictMode>
      <PrimeReactProvider value={{ unstyled: true }}>
        <StatusPage />
      </PrimeReactProvider>
    </StrictMode>,
  );
}
