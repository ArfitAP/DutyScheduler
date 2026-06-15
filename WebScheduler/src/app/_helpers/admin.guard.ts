import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { TokenStorageService } from '../_services/token-storage.service';

/**
 * Allows navigation to admin-only routes only when the logged-in user has the
 * ROLE_ADMIN role. Everyone else is redirected to the home page. The backend
 * additionally enforces this with @PreAuthorize, so this guard is purely for UX.
 */
export const adminGuard: CanActivateFn = () => {
  const tokenStorage = inject(TokenStorageService);
  const router = inject(Router);

  const user = tokenStorage.getToken() ? tokenStorage.getUser() : null;
  const roles: string[] = user?.roles ?? [];

  if (roles.includes('ROLE_ADMIN')) {
    return true;
  }

  return router.parseUrl('/home');
};
