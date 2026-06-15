import { Injectable } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';
import { map } from 'rxjs/operators';
import { AppSettings } from 'src/app/_services/app.settings';
import { IAdminUser } from 'src/app/_models/AdminUser';

@Injectable({
  providedIn: 'root'
})
export class AdminService {

  private baseUrl = AppSettings.API_ENDPOINT + 'schedule';

  constructor(private http: HttpClient) { }

  getUsers(): Observable<IAdminUser[]> {
    return this.http.get(this.baseUrl + '/admin/users', { responseType: 'text' })
      .pipe(map(data => JSON.parse(data)));
  }

  setAdmin(username: string, admin: boolean): Observable<boolean> {
    return this.http.post(this.baseUrl + '/setUserRole', { username, active: admin }, { responseType: 'text' })
      .pipe(map(data => JSON.parse(data)));
  }

  changePassword(username: string, newPassword: string): Observable<boolean> {
    return this.http.post(this.baseUrl + '/admin/changePassword', { username, newPassword }, { responseType: 'text' })
      .pipe(map(data => JSON.parse(data)));
  }
}
