// jest-dom adds custom jest matchers for asserting on DOM nodes.
// allows you to do things like:
// expect(element).toHaveTextContent(/react/i)
// learn more: https://github.com/testing-library/jest-dom
import '@testing-library/jest-dom';

// TEMP DEBUG - will be removed
const __origConsoleError = console.error;
console.error = (...args) => {
  if (typeof args[0] === 'string' && args[0].includes('not wrapped in act')) {
    __origConsoleError('[ACT WARNING DURING TEST]', expect.getState().currentTestName);
  }
  __origConsoleError(...args);
};
