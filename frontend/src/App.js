import { BrowserRouter, Route, Routes } from 'react-router-dom';
import './App.css';
import NavBar from './components/NavBar';
import TradingProfitDashboard from './components/TradingProfitDashboard';
import ItemDetailPage from './components/ItemDetailPage';
import MarketPage from './components/market/MarketPage';
import InterHubPage from './components/interhub/InterHubPage';
import InterHubItemPage from './components/interhub/InterHubItemPage';
import AppraisalPage from './components/appraisal/AppraisalPage';

function App() {
  return (
    <div className="App">
      <BrowserRouter>
        <NavBar />
        <main className="App__content">
          <Routes>
            <Route
              path="/"
              element={
                <>
                  <h1>Trading Profit Dashboard</h1>
                  <TradingProfitDashboard />
                </>
              }
            />
            <Route path="/items/:typeId" element={<ItemDetailPage />} />
            <Route path="/market" element={<MarketPage />} />
            <Route path="/market/:typeId" element={<MarketPage />} />
            <Route path="/inter-hub" element={<InterHubPage />} />
            <Route path="/inter-hub/:typeId" element={<InterHubItemPage />} />
            <Route path="/appraisal" element={<AppraisalPage />} />
          </Routes>
        </main>
      </BrowserRouter>
    </div>
  );
}

export default App;
