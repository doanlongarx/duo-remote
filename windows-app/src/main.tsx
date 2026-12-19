import React from 'react';
import ReactDOM from 'react-dom/client';
import './styles/theme.css';
import { App } from './App';
import { FloatingControlWindow } from './components/FloatingControlWindow';

const isFloatingControl =
  window.location.hash.startsWith('#/floating-control') ||
  window.location.hash.startsWith('#floating-control');

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    {isFloatingControl ? <FloatingControlWindow /> : <App />}
  </React.StrictMode>
);
