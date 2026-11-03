import React, { useState, useEffect, useRef } from 'react';
import { useSearchParams, useNavigate, useLocation } from 'react-router-dom';
import { Card, Button } from '../components/common';
import { SearchPanel } from '../components/common/SearchPanel';
import { useCurrency } from '../context/CurrencyContext';
import { useAuth } from '../context/AuthContext';
import { tripsApi, type TripResponse } from '../api/trips';
import './SearchPage.css';

export const SearchPage: React.FC = () => {
  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  const location = useLocation();
  const { formatPrice } = useCurrency();
  const { isAuthenticated } = useAuth();

  const [isAuthModalOpen, setIsAuthModalOpen] = useState(false);
  const [showSoldOutModal, setShowSoldOutModal] = useState(false);

  useEffect(() => {
    if (location.state?.showSoldOutModal) {
      setShowSoldOutModal(true);
      // clear router state
      window.history.replaceState({}, document.title);
    }
  }, [location.state]);

  const fromCity = searchParams.get('fromCity') || '';
  const fromTerminalId = searchParams.get('fromTerminalId');
  const toCity = searchParams.get('toCity') || '';
  const toTerminalId = searchParams.get('toTerminalId');
  const date = searchParams.get('date') || '';
  const passengers = Number(searchParams.get('passengers')) || 1;

  const [trips, setTrips] = useState<TripResponse[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [sortBy, setSortBy] = useState<'earliest' | 'cheapest' | 'fastest'>('earliest');
  const [isSortOpen, setIsSortOpen] = useState(false);
  const sortDropdownRef = useRef<HTMLDivElement>(null);

  // Click outside listener for sort dropdown
  useEffect(() => {
    const handleClickOutside = (e: MouseEvent) => {
      if (sortDropdownRef.current && !sortDropdownRef.current.contains(e.target as Node)) {
        setIsSortOpen(false);
      }
    };
    document.addEventListener('mousedown', handleClickOutside);
    return () => document.removeEventListener('mousedown', handleClickOutside);
  }, []);

  // Search trips when params change
  useEffect(() => {
    if (fromCity && toCity && date) {
      const fetchTrips = async () => {
        setLoading(true);
        setError('');
        try {
          const params = {
            fromCity,
            fromTerminalId: fromTerminalId ? Number(fromTerminalId) : null,
            toCity,
            toTerminalId: toTerminalId ? Number(toTerminalId) : null,
            date,
            passengers
          };
          const data = await tripsApi.search(params);
          setTrips(data);
          if (data.length === 0) {
            setError('No trips found matching your query. Try a different date or locations.');
          }
        } catch {
          setError('Failed to search trips. Please try again.');
          setTrips([]);
        } finally {
          setLoading(false);
        }
      };
      fetchTrips();
    } else {
      setTrips([]);
    }
  }, [fromCity, fromTerminalId, toCity, toTerminalId, date, passengers]);

  // Group trips by departure date (YYYY-MM-DD) in local timezone
  const groupTripsByDate = (tripsList: TripResponse[]) => {
    const groups: { [key: string]: TripResponse[] } = {};
    tripsList.forEach(trip => {
      const d = new Date(trip.departureDatetime);
      const yyyy = d.getFullYear();
      const mm = String(d.getMonth() + 1).padStart(2, '0');
      const dd = String(d.getDate()).padStart(2, '0');
      const dateKey = `${yyyy}-${mm}-${dd}`;
      if (!groups[dateKey]) {
        groups[dateKey] = [];
      }
      groups[dateKey].push(trip);
    });
    return groups;
  };

  const formatDateHeader = (dateStr: string) => {
    const [year, month, day] = dateStr.split('-').map(Number);
    const d = new Date(year, month - 1, day);
    return d.toLocaleDateString('en-US', {
      weekday: 'long',
      year: 'numeric',
      month: 'long',
      day: 'numeric'
    });
  };

  const formatTime = (datetime: string) => {
    return new Date(datetime).toLocaleTimeString('en-US', {
      hour: '2-digit',
      minute: '2-digit',
      hour12: false
    });
  };

  const getDaysDifference = (departure: string, arrival: string) => {
    const depDate = new Date(departure);
    const arrDate = new Date(arrival);
    const depMidnight = new Date(depDate.getFullYear(), depDate.getMonth(), depDate.getDate());
    const arrMidnight = new Date(arrDate.getFullYear(), arrDate.getMonth(), arrDate.getDate());
    const diffTime = arrMidnight.getTime() - depMidnight.getTime();
    return Math.round(diffTime / (1000 * 60 * 60 * 24));
  };

  const formatDuration = (departure: string, arrival: string) => {
    const start = new Date(departure);
    const end = new Date(arrival);
    const diff = (end.getTime() - start.getTime()) / (1000 * 60);
    const hours = Math.floor(diff / 60);
    const mins = Math.round(diff % 60);
    return `${hours}h ${mins}m`;
  };

  // Client-side sorting logic
  const getSortedTrips = (tripsList: TripResponse[]) => {
    const tripsCopy = [...tripsList];
    if (sortBy === 'cheapest') {
      return tripsCopy.sort((a, b) => a.price - b.price);
    }
    if (sortBy === 'fastest') {
      return tripsCopy.sort((a, b) => {
        const durationA = new Date(a.arrivalDatetime).getTime() - new Date(a.departureDatetime).getTime();
        const durationB = new Date(b.arrivalDatetime).getTime() - new Date(b.departureDatetime).getTime();
        return durationA - durationB;
      });
    }
    // default earliest
    return tripsCopy.sort((a, b) => new Date(a.departureDatetime).getTime() - new Date(b.departureDatetime).getTime());
  };

  const handleCardClick = (tripId: number) => {
    if (!isAuthenticated) {
      setIsAuthModalOpen(true);
    } else {
      navigate(`/trip/${tripId}${location.search}`);
    }
  };

  // Reusable redesigned trip card rendering matching the layout in the screenshot
  const renderTripCard = (trip: TripResponse) => {
    const isSoldOut = trip.availableSeats.length === 0;
    const isInsufficient = trip.availableSeats.length > 0 && trip.availableSeats.length < passengers;
    const isUnavailable = isSoldOut || isInsufficient;
    const hasNextDay = getDaysDifference(trip.departureDatetime, trip.arrivalDatetime) > 0;
    return (
      <Card
        key={trip.id}
        className={`trip-card-redesign ${isUnavailable ? 'disabled' : ''}`}
        hoverable={!isUnavailable}
        onClick={() => !isUnavailable && handleCardClick(trip.id)}
      >
        <div className="trip-card-main-row">
          <div className={`trip-timeline-col ${hasNextDay ? 'has-next-day' : ''}`}>
            <div className="trip-time-start">
              <span className="time">{formatTime(trip.departureDatetime)}</span>
            </div>

            <div className="trip-duration-line-container">
              <span className="duration-label">{formatDuration(trip.departureDatetime, trip.arrivalDatetime)}</span>
              <div className="duration-line-horizontal">
                <div className="dot start-dot" />
                <div className="line-connector" />
                <div className="dot end-dot" />
              </div>
            </div>

            <div className="trip-time-end">
              <span className="time">{formatTime(trip.arrivalDatetime)}</span>
              {(() => {
                const diff = getDaysDifference(trip.departureDatetime, trip.arrivalDatetime);
                return diff > 0 ? (
                  <span className="next-day-label">(+{diff} day{diff > 1 ? 's' : ''})</span>
                ) : null;
              })()}
            </div>

            <div className="trip-station-start">
              <span className="station">{trip.originTerminalName}</span>
            </div>

            <div className="trip-station-middle-spacer" />

            <div className="trip-station-end">
              <span className="station">{trip.destinationTerminalName}</span>
            </div>
          </div>

          <div className="trip-price-col desktop-price">
            <span className="trip-price-val">{formatPrice(trip.price)}</span>
            <span className="trip-price-sub">per seat</span>
          </div>
        </div>

        <div className="trip-card-footer-row">
          <div className="trip-footer-actions">
            <div className="trip-seats-badge">
              <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" className="seats-svg">
                <path d="M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2" />
                <circle cx="9" cy="7" r="4" />
                <path d="M23 21v-2a4 4 0 0 0-3-3.87" />
                <path d="M16 3.13a4 4 0 0 1 0 7.75" />
              </svg>
              <span>Seats: <strong className="seats-number">{trip.availableSeats.length}</strong></span>
            </div>

            <div className="trip-action-section-mobile">
              <div className="trip-price-col mobile-price">
                <span className="trip-price-val">{formatPrice(trip.price)}</span>
                <span className="trip-price-sub">per seat</span>
              </div>

              <div className="trip-action-wrapper">
                {isSoldOut ? (
                  <span className="sold-out-badge">Sold out</span>
                ) : isInsufficient ? (
                  <span className="insufficient-seats-badge">Not enough seats</span>
                ) : (
                  <Button
                    variant="primary"
                    className="trip-select-button"
                  >
                    Continue ➔
                  </Button>
                )}
              </div>
            </div>
          </div>
        </div>
      </Card>
    );
  };

  return (
    <div className="search-page">
      {/* Search Filters Panel */}
      <div className="search-page-panel-wrapper">
        <SearchPanel />
      </div>

      {/* Results */}
      <div className="results-section">
        {/* Row showing Results Count on the Left, Sort Tabs on the Right */}
        <div className="search-results-header-row">
          <div className="results-count-container">
            {!loading && fromCity && toCity && date && (
              <h2 className="results-count-text">
                Found {trips.length} trip{trips.length !== 1 ? 's' : ''}
              </h2>
            )}
          </div>

          {!loading && trips.length > 0 && (
            <div className="sort-dropdown-container" ref={sortDropdownRef}>
              <span className="sort-label">Sort by:</span>
              <button
                type="button"
                className="sort-dropdown-trigger"
                onClick={() => setIsSortOpen(prev => !prev)}
              >
                <span>{sortBy === 'earliest' ? 'Earliest' : sortBy === 'cheapest' ? 'Cheapest' : 'Fastest'}</span>
                <svg
                  viewBox="0 0 24 24"
                  width="14"
                  height="14"
                  stroke="currentColor"
                  strokeWidth="2.5"
                  fill="none"
                  className={`chevron-icon ${isSortOpen ? 'open' : ''}`}
                >
                  <polyline points="6 9 12 15 18 9" />
                </svg>
              </button>

              {isSortOpen && (
                <div className="sort-dropdown-menu">
                  <button
                    type="button"
                    className={`sort-dropdown-option ${sortBy === 'earliest' ? 'active' : ''}`}
                    onClick={() => {
                      setSortBy('earliest');
                      setIsSortOpen(false);
                    }}
                  >
                    Earliest
                  </button>
                  <button
                    type="button"
                    className={`sort-dropdown-option ${sortBy === 'cheapest' ? 'active' : ''}`}
                    onClick={() => {
                      setSortBy('cheapest');
                      setIsSortOpen(false);
                    }}
                  >
                    Cheapest
                  </button>
                  <button
                    type="button"
                    className={`sort-dropdown-option ${sortBy === 'fastest' ? 'active' : ''}`}
                    onClick={() => {
                      setSortBy('fastest');
                      setIsSortOpen(false);
                    }}
                  >
                    Fastest
                  </button>
                </div>
              )}
            </div>
          )}
        </div>

        {loading && (
          <div className="loading-state">
            <div className="loading-spinner" />
            <p>Searching for trips...</p>
          </div>
        )}

        {error && !loading && (
          <div className="error-state">
            <p>{error}</p>
          </div>
        )}

        {!loading && trips.length > 0 && (() => {
          const sortedTrips = getSortedTrips(trips);
          const groupedTrips = groupTripsByDate(sortedTrips);

          return (
            <div className="trips-list-grouped">
              {Object.keys(groupedTrips).sort().map((dateKey) => {
                const dateTrips = groupedTrips[dateKey];
                return (
                  <div key={dateKey} className="date-group">
                    <div className="date-group-header">
                      <div className="date-group-header-content">
                        <svg viewBox="0 0 24 24" width="14" height="14" stroke="currentColor" strokeWidth="2.5" fill="none" strokeLinecap="round" strokeLinejoin="round" className="date-icon">
                          <rect x="3" y="4" width="18" height="18" rx="2" ry="2" />
                          <line x1="16" y1="2" x2="16" y2="6" />
                          <line x1="8" y1="2" x2="8" y2="6" />
                          <line x1="3" y1="10" x2="21" y2="10" />
                        </svg>
                        <span>{formatDateHeader(dateKey)}</span>
                      </div>
                    </div>
                    <div className="date-group-trips">
                      {dateTrips.map(trip => renderTripCard(trip))}
                    </div>
                  </div>
                );
              })}
            </div>
          );
        })()}
      </div>

      {isAuthModalOpen && (
        <div className="logout-modal-overlay" onClick={() => setIsAuthModalOpen(false)}>
          <div className="logout-modal-card" onClick={(e) => e.stopPropagation()}>
            <div className="modal-icon">
              <svg viewBox="0 0 24 24" width="28" height="28" stroke="var(--primary)" strokeWidth="2" fill="none">
                <path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z" />
              </svg>
            </div>
            <h2>Login Required</h2>
            <p>In the current version of the application, booking is only available to registered users.</p>
            <div className="modal-buttons">
              <Button variant="ghost" onClick={() => setIsAuthModalOpen(false)}>
                Cancel
              </Button>
              <Button
                variant="primary"
                onClick={() => {
                  setIsAuthModalOpen(false);
                  navigate(`/login?redirectTo=${encodeURIComponent(`/search${location.search}`)}`);
                }}
              >
                Login
              </Button>
            </div>
          </div>
        </div>
      )}
      {showSoldOutModal && (
        <div className="logout-modal-overlay" onClick={() => setShowSoldOutModal(false)}>
          <div className="logout-modal-card" onClick={(e) => e.stopPropagation()}>
            <div className="modal-icon">
              <svg viewBox="0 0 24 24" width="28" height="28" stroke="var(--primary)" strokeWidth="2" fill="none">
                <circle cx="12" cy="12" r="10" />
                <line x1="12" y1="8" x2="12" y2="12" />
                <line x1="12" y1="16" x2="12.01" y2="16" />
              </svg>
            </div>
            <h2>Seats Taken</h2>
            <p>We are sorry, but the remaining seats on this trip have just been booked by another user. This trip is now sold out.</p>
            <div className="modal-buttons">
              <Button variant="primary" onClick={() => setShowSoldOutModal(false)}>
                Confirm
              </Button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
};

export default SearchPage;
