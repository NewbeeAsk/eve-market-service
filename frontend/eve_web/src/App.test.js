import { render, screen } from '@testing-library/react';
import App from './App';

describe('App', () => {
  beforeEach(() => {
    global.fetch = jest.fn().mockReturnValue(new Promise(() => {}));
  });

  afterEach(() => {
    delete global.fetch;
  });

  test('renders the trading profit dashboard instead of the CRA boilerplate', () => {
    render(<App />);

    expect(screen.queryByText(/learn react/i)).not.toBeInTheDocument();
    expect(screen.getByText(/loading trading profit data/i)).toBeInTheDocument();
  });
});
