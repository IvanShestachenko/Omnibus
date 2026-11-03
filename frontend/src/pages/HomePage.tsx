import React, { useState, useEffect } from 'react';
import { SearchPanel } from '../components/common/SearchPanel';
import { useCurrency } from '../context/CurrencyContext';
import { useAuth } from '../context/AuthContext';
import { routesApi, type RouteResponse, type TripInfo } from '../api/routes';
import { terminalsApi, type TerminalResponse } from '../api/terminals';
import layer1Img1280 from '../assets/layer_1_cut-1280.webp';
import layer2Img1280 from '../assets/layer_2_cut-1280.webp';
import layer3Img1280 from '../assets/layer_3_cut-1280.webp';
import layer4Img1280 from '../assets/layer_4_cut-1280.webp';
import layer1Img1920 from '../assets/layer_1_cut-1920.webp';
import layer2Img1920 from '../assets/layer_2_cut-1920.webp';
import layer3Img1920 from '../assets/layer_3_cut-1920.webp';
import layer4Img1920 from '../assets/layer_4_cut-1920.webp';
import layer1Img2560 from '../assets/layer_1_cut-2560.webp';
import layer2Img2560 from '../assets/layer_2_cut-2560.webp';
import layer3Img2560 from '../assets/layer_3_cut-2560.webp';
import layer4Img2560 from '../assets/layer_4_cut-2560.webp';
import layer1Img from '../assets/layer_1_cut.webp';
import layer2Img from '../assets/layer_2_cut.webp';
import layer3Img from '../assets/layer_3_cut.webp';
import layer4Img from '../assets/layer_4_cut.webp';
import {
  ParallaxBanner,
  type ParallaxLayerSet,
} from '../components/common/ParallaxBanner/ParallaxBanner';
import { CoachDeckPlan } from '../components/common/CoachDeckPlan/CoachDeckPlan';
import './HomePage.css';

// The banner picks the smallest set that covers its width at up to 2x density.
const heroLayerSets: ParallaxLayerSet[] = [
  { width: 1280, layers: [layer1Img1280, layer2Img1280, layer3Img1280, layer4Img1280] },
  { width: 1920, layers: [layer1Img1920, layer2Img1920, layer3Img1920, layer4Img1920] },
  { width: 2560, layers: [layer1Img2560, layer2Img2560, layer3Img2560, layer4Img2560] },
  { width: 3608, layers: [layer1Img, layer2Img, layer3Img, layer4Img] },
];

const backupTrips: TripInfo[] = [
  { from: 'Prague', to: 'Brno', price: 8.36, fromCountry: 'Czech Republic', toCountry: 'Czech Republic' },
  { from: 'Berlin', to: 'Munich', price: 23.41, fromCountry: 'Germany', toCountry: 'Germany' },
  { from: 'Paris', to: 'Marseille', price: 29.93, fromCountry: 'France', toCountry: 'France' },
  { from: 'Warsaw', to: 'Kraków', price: 11.30, fromCountry: 'Poland', toCountry: 'Poland' }
];

interface NetworkStats {
  routes: number;
  cities: number;
  countries: number;
}

// Counted from the same timetable the search runs on, so the figures cannot drift from the data.
const countNetwork = (routes: RouteResponse[], terminals: TerminalResponse[]): NetworkStats => {
  const countryByTerminal = new Map(terminals.map((terminal) => [terminal.name, terminal.country]));
  const activeRoutes = routes.filter((route) => route.isActive);
  const cities = new Set<string>();
  const countries = new Set<string>();

  for (const route of activeRoutes) {
    for (const stop of route.stops) {
      const country = countryByTerminal.get(stop.terminalName);
      cities.add(`${stop.city}|${country ?? ''}`);
      if (country) countries.add(country);
    }
  }

  return { routes: activeRoutes.length, cities: cities.size, countries: countries.size };
};

export const HomePage: React.FC = () => {
  const { user } = useAuth();
  const { formatPrice } = useCurrency();
  const [popularTrips, setPopularTrips] = useState<TripInfo[]>(backupTrips);
  const [networkStats, setNetworkStats] = useState<NetworkStats | null>(null);

  useEffect(() => {
    const fetchPopularTrips = async () => {
      try {
        const selected = await routesApi.getPopular(user?.country);
        setPopularTrips(selected);
      } catch (err) {
        console.error('Failed to calculate popular trips, using backups', err);
        setPopularTrips(backupTrips);
      }
    };

    fetchPopularTrips();
  }, [user]);

  useEffect(() => {
    let cancelled = false;
    const fetchNetworkStats = async () => {
      try {
        const [routes, terminals] = await Promise.all([routesApi.getAll(), terminalsApi.getAll()]);
        if (!cancelled) setNetworkStats(countNetwork(routes, terminals));
      } catch (err) {
        console.error('Failed to count the route network, hiding the figures', err);
      }
    };

    fetchNetworkStats();
    return () => {
      cancelled = true;
    };
  }, []);

  // The backend tops the list up with trips from elsewhere when the user's country has fewer than four.
  const userCountry = user?.country?.trim().toLowerCase();
  const tripsFromUserCountry = !!userCountry
    && popularTrips.every((trip) => trip.fromCountry.toLowerCase() === userCountry);

  // Populates the Search Panel inputs with the selected popular route cities
  const handleQuickSearch = (fromCity: string, toCity: string) => {
    const event = new CustomEvent('popular-route-select', {
      detail: { fromCity, toCity }
    });
    window.dispatchEvent(event);

    const element = document.getElementById('search-panel');
    if (element) {
      element.scrollIntoView({ behavior: 'smooth', block: 'center' });
    }
  };

  return (
    <div className="home-page">
      {/* Hero Section */}
      <section className="hero-section">
        <div className="hero-background-gradient" />

        <div className="hero-content">
          <div className="hero-banner-container">
            <ParallaxBanner
              layerSets={heroLayerSets}
              altText="Illustration of an Omnibus coach on a motorway at sunset, with a city skyline behind it"
            />
            <div className="hero-text-overlay">
              <h1 className="hero-title">Travel by bus all across Europe</h1>
            </div>
          </div>

          {/* Floating Search Panel */}
          <div id="search-panel">
            <SearchPanel />
          </div>
        </div>
      </section>

      {/* Featured Trips Section */}
      <section className="popular-routes-section" id="popular-routes">
        <div className="section-container">
          <h2 className="section-title">
            {tripsFromUserCountry ? `Routes from ${user?.country}` : 'Featured Trips'}
          </h2>
          <p className="section-subtitle">
            {tripsFromUserCountry
              ? `Domestic and international connections starting in ${user?.country}`
              : 'A few connections from our timetable'}
          </p>

          <div className="routes-grid">
            {popularTrips.map((route, idx) => (
              <div key={idx} className="route-shortcut-card" onClick={() => handleQuickSearch(route.from, route.to)}>
                <div className="route-shortcut-overlay" />
                <div className="route-shortcut-content">
                  <h3>{route.from} ➔ {route.to}</h3>
                  <span className="route-shortcut-price">from {formatPrice(route.price)}</span>
                </div>
              </div>
            ))}
          </div>
        </div>
      </section>

      {/* Statistics Section: hidden until the timetable loads, and if it cannot be loaded */}
      {networkStats && (
        <section className="stats-section">
          <div className="section-container">
            <div className="stats-grid">
              <div className="stat-item">
                <div className="stat-number">{networkStats.routes}</div>
                <div className="stat-label">Active Routes</div>
              </div>
              <div className="stat-item">
                <div className="stat-number">{networkStats.cities}</div>
                <div className="stat-label">Cities</div>
              </div>
              <div className="stat-item">
                <div className="stat-number">{networkStats.countries}</div>
                <div className="stat-label">Countries</div>
              </div>
            </div>
          </div>
        </section>
      )}

      {/* Features Section */}
      <section className="features-section">
        <div className="features-container">
          <h2 className="section-title">Why Choose <span className="text-brand-navy">Omnibus</span></h2>
          <p className="section-subtitle">What you get when you book with Omnibus</p>

          <div className="features-grid">
            <div className="feature-card">
              <div className="feature-icon">
                <svg viewBox="0 0 24 24" width="44" height="44" stroke="currentColor" strokeWidth="2" fill="none" strokeLinecap="round" strokeLinejoin="round">
                  <rect x="2" y="2" width="20" height="20" rx="5" />
                  <path d="M12 6v12M15 9H11.5a2.5 2.5 0 0 0 0 5h2a2.5 2.5 0 0 1 0 5H9" />
                </svg>
              </div>
              <h3>Clear Prices</h3>
              <p>The fare in search results is the fare you pay. A panoramic front-row seat costs extra, and the seat map shows how much.</p>
            </div>

            <div className="feature-card">
              <div className="feature-icon">
                <svg viewBox="11 12 78 78" width="44" height="44" fill="currentColor">
                  {/* Headrest Left Segment */}
                  <path d="M 40,13 H 42.5 V 25 H 40 C 38.9,25 38,24.1 38,23 V 15 C 38,13.9 38.9,13 40,13 Z" />
                  {/* Headrest Middle Segment */}
                  <rect x="45.5" y="13" width="9" height="12" rx="1.5" />
                  {/* Headrest Right Segment */}
                  <path d="M 57.5,13 H 60 C 61.1,13 62,13.9 62,15 V 23 C 62,24.1 61.1,25 60,25 H 57.5 V 13 Z" />

                  {/* Backrest Wings */}
                  <path d="M 34,27 C 35.5,27 36.5,28 37,29 C 35.8,35 35,45 35,79 H 28.2 C 28.2,70 28.5,50 31,38 C 32,33 33,29 34,27 Z" />
                  <path d="M 66,27 C 64.5,27 63.5,28 63,29 C 64.2,35 65,45 65,79 H 71.8 C 71.8,70 71.5,50 69,38 C 68,33 67,29 66,27 Z" />

                  {/* Backrest Center Section */}
                  {/* Top block with slot */}
                  <path fillRule="evenodd" d="M 40,27 H 60 C 60.5,29 60.8,32 61,39 H 39 C 39.2,32 39.5,29 40,27 Z M 56,33 H 44 C 43.2,33 42.5,33.7 42.5,34.5 C 42.5,35.3 43.2,36 44,36 H 56 C 56.8,36 57.5,35.3 57.5,34.5 C 57.5,33.7 56.8,33 56,33 Z" />
                  {/* Second block */}
                  <path d="M 38.8,41 H 61.2 V 51 H 38.8 Z" />
                  {/* Third block */}
                  <path d="M 38.3,53 H 61.7 V 63 H 38.3 Z" />
                  {/* Fourth block */}
                  <path d="M 38,65 H 62 V 79 H 38 Z" />

                  {/* Bottom Cradle */}
                  <path d="M 30,71 A 3,3 0 0 0 24,71 V 81 C 24,85.4 27.6,89 32,89 H 68 C 72.4,89 76,85.4 76,81 V 71 A 3,3 0 0 0 70,71 V 77 C 70,79.8 67.8,82 65,82 H 35 C 32.2,82 30,79.8 30,77 Z" />
                </svg>
              </div>
              <h3>Choose Your Seat</h3>
              <p>Pick a seat for every passenger on the coach plan when you book.</p>
            </div>

            <div className="feature-card">
              <div className="feature-icon">
                <svg viewBox="0 0 24 24" width="44" height="44" stroke="currentColor" strokeWidth="2" fill="none" strokeLinecap="round" strokeLinejoin="round">
                  <path d="M21.5 2v6h-6" />
                  <path d="M21.34 15.57a10 10 0 1 1-.57-8.38l.73-.73" />
                  <polyline points="12 6 12 12 16 14" />
                </svg>
              </div>
              <h3>Seats Held While You Pay</h3>
              <p>Your seats stay reserved for 10 minutes while you complete the card payment.</p>
            </div>

            <div className="feature-card">
              <div className="feature-icon">
                <svg viewBox="15 15 72 72" width="44" height="44" fill="currentColor">
                  {/* Connectors */}
                  <line x1="36" y1="56" x2="70" y2="62" stroke="currentColor" strokeWidth="4.5" strokeLinecap="round" />
                  <line x1="70" y1="62" x2="45" y2="78" stroke="currentColor" strokeWidth="4.5" strokeLinecap="round" />

                  {/* Top-left Crescent */}
                  <path d="M 20,52 C 18,55 22,61 30,61 C 38,61 42,55 40,52 C 39,50.5 37.5,50.5 36.5,52 C 35,54 33,55 30,55 C 27,55 25,54 23.5,52 C 22.5,50.5 21,50.5 20,52 Z" />

                  {/* Right Ellipse */}
                  <ellipse cx="70" cy="62" rx="13" ry="7" />

                  {/* Bottom Ellipse */}
                  <ellipse cx="45" cy="78" rx="14" ry="8" />

                  {/* Map Pin */}
                  <path fillRule="evenodd" d="M 30,50 C 26,42 19,37 19,28 C 19,21.9 23.9,17 30,17 C 36.1,17 41,21.9 41,28 C 41,37 34,42 30,50 Z M 30,23.5 C 27.5,23.5 25.5,25.5 25.5,28 C 25.5,30.5 27.5,32.5 30,32.5 C 32.5,32.5 34.5,30.5 34.5,28 C 34.5,25.5 32.5,23.5 30,23.5 Z" />
                </svg>
              </div>
              <h3>Wide Network</h3>
              <p>Routes from Lisbon to Kyiv and from Bergen to Sofia.</p>
            </div>
          </div>
        </div>
      </section>


      {/* Fleet Section */}
      <section className="fleet-section">
        <div className="fleet-container">
          <div className="fleet-header">
            <h2 className="section-title">Our Fleet</h2>
            <p className="section-subtitle">This is the seat plan you choose from when you book</p>
          </div>

          <div className="fleet-content-grid">
            <figure className="fleet-plan-column">
              <div className="fleet-plan-card">
                <CoachDeckPlan />
              </div>
              <figcaption className="fleet-plan-facts">
                <span><strong>53</strong> seats</span>
                <span><strong>2+2</strong> layout</span>
                <span>Panoramic front row</span>
                <span>WC on board</span>
              </figcaption>
            </figure>

            <div className="fleet-text-column">
              <h3>Setra S 515 HD</h3>
              <p className="fleet-description">
                A 53-seat long-distance coach with a 2+2 layout. The four front-row seats have a panoramic view
                and cost a little more. The WC is next to the middle door.
              </p>
            </div>
          </div>
        </div>
      </section>


    </div>
  );
};

export default HomePage;
